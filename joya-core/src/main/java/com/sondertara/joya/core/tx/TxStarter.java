package com.sondertara.joya.core.tx;

import com.sondertara.joya.core.kernel.ExecutionKernel;
import com.sondertara.joya.core.kernel.support.Internal;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.sql.SQLException;
import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.ThreadLocalRandom;
import java.util.stream.Stream;

/**
 * 事务启动器 —— 流式不可变配置 + 终端操作与死锁退避重试编排。
 *
 * <pre>{@code
 * joya.tx(tx -> { ... });                                           // 快捷无返回值
 * Long id = joya.txCall(tx -> tx.of(User.class).insert(u).generatedKey(Long.class));
 * joya.tx().readOnly().timeoutSeconds(30).run(tx -> { ... });
 * try (Tx tx = joya.tx().serializable().begin()) { ...; tx.commit(); }   // 跨方法 / RAII
 *
 * static final TxStarter REPORT = joya.tx().readOnly().timeoutSeconds(30);  // 可复用
 * }</pre>
 */
public final class TxStarter {

    private static final Logger log = LoggerFactory.getLogger(TxStarter.class);
    private static final long BASE_RETRY_DELAY_MS = 10L;
    private static final long MAX_RETRY_DELAY_MS = 500L;

    private final ExecutionKernel kernel;
    private final TxEngine txEngine;
    private final TxOptions options;

    @Internal
    public TxStarter(ExecutionKernel kernel, TxEngine txEngine, TxOptions options) {
        this.kernel = Objects.requireNonNull(kernel, "kernel must not be null");
        this.txEngine = Objects.requireNonNull(txEngine, "txEngine must not be null");
        this.options = Objects.requireNonNull(options, "options must not be null");
    }

    // ===== 流式配置（每个方法返回新实例） =====

    public TxStarter isolation(Isolation isolation) {
        return new TxStarter(kernel, txEngine, options.withIsolation(isolation));
    }

    public TxStarter serializable() {
        return isolation(Isolation.SERIALIZABLE);
    }

    public TxStarter readOnly() {
        return new TxStarter(kernel, txEngine, options.withReadOnly(true));
    }

    /** 事务超时：超时后后续语句抛 {@link TxTimeoutException}，并作为语句级 queryTimeout 下沉。 */
    public TxStarter timeoutSeconds(int seconds) {
        return timeout(Duration.ofSeconds(seconds));
    }

    public TxStarter timeout(Duration timeout) {
        return new TxStarter(kernel, txEngine, options.withTimeout(timeout));
    }

    /**
     * 声明需要开启全新独立事务（Spring 集成引擎下对应 {@code PROPAGATION_REQUIRES_NEW}，会挂起外层
     * {@code @Transactional} 并单独提交/回滚；纯 JDBC 引擎每次 {@code tx()} 本身即独立连接事务）。
     */
    public TxStarter requiresNew() {
        return new TxStarter(kernel, txEngine, options.withRequiresNew(true));
    }

    /**
     * 死锁 / 序列化失败（SQLState 40001 / 40P01，MySQL 1213 / 1205）时整体重试。
     *
     * <p>{@code maxAttempts} 为<b>最大总尝试次数（含首次执行）</b>：{@code 1} 表示不重试，至少传 {@code 2}
     * 才会在死锁回滚后重试。仅对根物理事务上的 {@link #run} / {@link #call} 生效：
     * <ul>
     *   <li>调用 {@link #begin()} 且 {@code maxAttempts > 1} 将直接抛出 {@link IllegalStateException}；</li>
     *   <li>在 Spring 中加入外层 {@code @Transactional} 且未配 {@link #requiresNew()} 时，{@code maxAttempts > 1}
     *       将直接 Fail-Fast 抛出 {@link TxException}（需改用 {@link #requiresNew()} 开启独立物理事务重试，
     *       或将根事务与重试上移至最外层入口并向下传递 {@code DataOps}）。</li>
     * </ul>
     * 每次重试开启全新的 {@link Tx} 实例重跑闭包，期间注册的 {@link Tx#afterCompletion} 仅在最终尝试完成时触发一次。
     */
    public TxStarter retryOnDeadlock(int maxAttempts) {
        if (maxAttempts < 1) {
            throw new IllegalArgumentException("maxAttempts must be at least 1: " + maxAttempts);
        }
        return new TxStarter(kernel, txEngine, options.withRetryAttempts(maxAttempts));
    }

    // ===== 终端操作 =====

    /**
     * 开启事务（RAII）：必须 {@code try-with-resources}，未 {@link Tx#commit()} 的部分在 close 时回滚。
     *
     * @throws IllegalStateException 若配置了 {@link #retryOnDeadlock(int)}（{@code maxAttempts > 1}），
     *                               手动生命周期无法编排重试，必须改用 {@link #run} 或 {@link #call}
     */
    public Tx begin() {
        if (options.retryAttempts() > 1) {
            throw new IllegalStateException(
                    "retryOnDeadlock(" + options.retryAttempts()
                            + ") is only supported by run() and call(), not manual begin().");
        }
        return open();
    }

    /** 由引擎开启物理会话，并统一包装为唯一的 {@link Tx} 实现 {@link TxImpl}。 */
    private TxImpl open() {
        TxSession session = txEngine.open(kernel.connections(), kernel.settings(), options);
        try {
            return new TxImpl(kernel, session);
        } catch (Throwable wrapFailure) {
            try {
                session.close();
            } catch (Throwable closeFailure) {
                wrapFailure.addSuppressed(closeFailure);
            }
            throw wrapFailure;
        }
    }

    /** 在事务中执行：正常结束提交，异常回滚并原样抛出业务异常。 */
    public void run(TxConsumer body) {
        Objects.requireNonNull(body, "body must not be null");
        call(tx -> {
            body.accept(tx);
            return null;
        });
    }

    /**
     * 在事务中执行并返回结果（遵循不变量 I8：业务异常始终为主异常，回滚或关闭异常作为 {@code suppressed} 附加）。
     */
    public <R> R call(TxCallback<R> body) {
        Objects.requireNonNull(body, "body must not be null");
        int maxAttempts = Math.max(1, options.retryAttempts());
        int attempt = 1;
        while (true) {
            TxImpl tx = open();
            if (maxAttempts > 1) {
                tx.deferCompletionCallbacks(true);
            }
            boolean succeeded = false;
            try {
                R result = body.apply(tx);
                if (result instanceof Stream<?> && tx.hasTransactionalStreams()) {
                    throw new TxException("A transactional Stream must be consumed inside the transaction; "
                            + "returning it from txCall is not allowed.");
                }
                if (!tx.isCompleted()) {
                    tx.commit();
                }
                succeeded = true;
                return result;
            } catch (Throwable primary) {
                boolean cleanupSucceeded = rollbackAndCloseQuietly(tx, primary);
                boolean confirmedRolledBack = tx.isPhysicalRollbackConfirmed();
                if (maxAttempts > 1 && isRetryable(primary) && attempt < maxAttempts && cleanupSucceeded) {
                    if (confirmedRolledBack) {
                        if (!sleepBeforeRetry(attempt, primary)) {
                            tx.fireCompletionCallbacks();
                            throw compose(primary);
                        }
                        attempt++;
                        continue;
                    }
                    log.warn("Skipping deadlock retry (attempt={}/{}) because physical rollback was not "
                                    + "confirmed (outcome={}).",
                            attempt, maxAttempts, tx.outcome());
                }
                tx.fireCompletionCallbacks();
                throw compose(primary);
            } finally {
                if (succeeded) {
                    try {
                        tx.close();
                    } catch (Throwable closeFailure) {
                        log.warn("Failed to close transaction resources", closeFailure);
                    }
                    tx.fireCompletionCallbacks();
                }
            }
        }
    }

    public TxOptions options() {
        return options;
    }

    /**
     * 是否可重试：仅明确的死锁 / 串行化冲突（SQLState 40001、40P01，以及 MySQL 死锁/锁等待错误码 1213/1205），
     * 排除结果未知的 40003（statement_completion_unknown）以避免非幂等写入重复执行。
     */
    static boolean isRetryable(Throwable t) {
        Throwable cursor = t;
        int depth = 0;
        while (cursor != null && depth++ < 20) {
            if (cursor instanceof SQLException se) {
                String state = se.getSQLState();
                if ("40001".equals(state) || "40P01".equalsIgnoreCase(state)) {
                    return true;
                }
                int vendorCode = se.getErrorCode();
                if (vendorCode == 1213 || vendorCode == 1205) {
                    return true;
                }
            }
            cursor = cursor.getCause();
        }
        return false;
    }

    private static boolean sleepBeforeRetry(int attempt, Throwable primary) {
        long expDelay = Math.min(MAX_RETRY_DELAY_MS, BASE_RETRY_DELAY_MS * (1L << Math.min(attempt - 1, 6)));
        long jitter = ThreadLocalRandom.current().nextLong(BASE_RETRY_DELAY_MS);
        try {
            Thread.sleep(expDelay + jitter);
            return true;
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            primary.addSuppressed(ie);
            return false;
        }
    }

    private static RuntimeException compose(Throwable primary) {
        if (primary instanceof RuntimeException re) {
            return re;
        }
        if (primary instanceof Error err) {
            throw err;
        }
        return new TxException("Transaction failed.", primary);
    }

    private static boolean rollbackAndCloseQuietly(TxImpl tx, Throwable primary) {
        boolean succeeded = true;
        if (!tx.isCompleted()) {
            try {
                tx.rollback();
            } catch (Throwable rollbackFailure) {
                succeeded = false;
                primary.addSuppressed(rollbackFailure);
            }
        }
        try {
            tx.close();
        } catch (Throwable closeFailure) {
            succeeded = false;
            primary.addSuppressed(closeFailure);
        }
        return succeeded;
    }
}
