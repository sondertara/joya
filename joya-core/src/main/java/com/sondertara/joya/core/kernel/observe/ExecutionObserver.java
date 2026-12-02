package com.sondertara.joya.core.kernel.observe;

import com.sondertara.joya.core.kernel.executor.RowCursor;
import com.sondertara.joya.core.kernel.statement.SqlStatement;
import com.sondertara.joya.core.kernel.support.Ordered;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;
import java.util.Objects;
import java.util.Spliterator;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;

/**
 * 执行观测编排器：把 {@link SqlExecutionListener} 的 before / after / onError / onStreamClosed 回调
 * 包装在一次执行外围。监听器按 {@code order()} 升序（同值按类名字典序）在首次执行时惰性排序一次
 * （扩展点可能是容器启动期的循环依赖代理，构造期读取 {@code order()} 不可靠），
 * 监听器自身抛出的异常只记录日志，不影响执行；监听器为空时零额外开销。
 */
public final class ExecutionObserver {

    private static final Logger log = LoggerFactory.getLogger(ExecutionObserver.class);

    private final List<SqlExecutionListener> listeners;
    private final @Nullable String clientName;
    private volatile List<SqlExecutionListener> orderedListeners;

    public ExecutionObserver(List<SqlExecutionListener> listeners) {
        this(listeners, null);
    }

    public ExecutionObserver(List<SqlExecutionListener> listeners, @Nullable String clientName) {
        this.listeners = listeners == null ? List.of() : List.copyOf(listeners);
        this.clientName = (clientName == null || clientName.isBlank()) ? null : clientName.trim();
    }

    private List<SqlExecutionListener> orderedListeners() {
        List<SqlExecutionListener> local = orderedListeners;
        if (local == null) {
            synchronized (this) {
                local = orderedListeners;
                if (local == null) {
                    local = Ordered.sort(listeners);
                    orderedListeners = local;
                }
            }
        }
        return local;
    }

    /** 已注册的监听器列表（供 {@code bind} 派生视图复用）。 */
    public List<SqlExecutionListener> listeners() {
        return listeners;
    }

    /** 是否注册了任何监听器（供调用方在无监听时跳过观测视图对象分配）。 */
    public boolean hasListeners() {
        return !listeners.isEmpty();
    }

    @FunctionalInterface
    public interface StreamCloseRegistrar {
        <T> Stream<T> register(Stream<T> stream, Runnable cleanup);
    }

    /**
     * 基于 Pull {@link RowCursor} 的单层流式观测装配：
     * <ul>
     *   <li>仅构建唯一一层 {@link Stream} 与唯一 {@code closeRegistrar} 关闭钩子；</li>
     *   <li>将“游标推进与行映射”与“下游消费”物理分离，零每行 Lambda 分配且绝不把业务消费异常误报为 {@code onError}；</li>
     *   <li>单调终态控制：流关闭（{@code onStreamClosed}）后不会再倒置补发 {@code onError}。</li>
     * </ul>
     */
    public <T> Stream<T> observeStream(SqlStatement statement, Supplier<RowCursor<T>> cursorSupplier) {
        return observeStream(statement, null, cursorSupplier, true, Stream::onClose);
    }

    public <T> Stream<T> observeStream(SqlStatement statement,
                                       SqlExecutionContext.@Nullable PaginationView page,
                                       Supplier<RowCursor<T>> cursorSupplier) {
        return observeStream(statement, page, cursorSupplier, true, Stream::onClose);
    }

    public <T> Stream<T> observeStream(SqlStatement statement,
                                       SqlExecutionContext.@Nullable PaginationView page,
                                       Supplier<RowCursor<T>> cursorSupplier,
                                       boolean eagerRelease,
                                       StreamCloseRegistrar closeRegistrar) {
        if (listeners.isEmpty()) {
            RowCursor<T> cursor = cursorSupplier.get();
            try {
                Stream<T> stream = StreamSupport.stream(
                        new CursorSpliterator<>(cursor, null, eagerRelease ? cursor::close : null), false);
                return closeRegistrar.register(stream, cursor::close);
            } catch (Throwable postError) {
                closeCursorQuietly(cursor, postError);
                throw postError;
            }
        }
        List<SqlExecutionListener> active = orderedListeners();
        SqlExecutionContext ctx = new SqlExecutionContext(statement, false, -1, clientName, page, true);
        for (SqlExecutionListener listener : active) {
            runListenerQuietly(() -> listener.beforeExecute(ctx), "beforeExecute");
        }
        long start = System.nanoTime();
        final RowCursor<T> cursor;
        try {
            cursor = cursorSupplier.get();
        } catch (Throwable error) {
            long elapsedNanos = System.nanoTime() - start;
            for (SqlExecutionListener listener : active) {
                runListenerQuietly(() -> listener.onError(ctx, error, elapsedNanos), "onError");
            }
            throw error;
        }
        try {
            SqlExecutionResult summary = SqlExecutionResult.rows(-1L)
                    .withElapsedNanos(System.nanoTime() - start);
            for (SqlExecutionListener listener : active) {
                runListenerQuietly(() -> listener.afterExecute(ctx, summary), "afterExecute");
            }
            AtomicBoolean closed = new AtomicBoolean();
            AtomicBoolean errorNotified = new AtomicBoolean();
            Consumer<Throwable> notifyError = error -> {
                if (!closed.get() && errorNotified.compareAndSet(false, true)) {
                    long elapsedNanos = System.nanoTime() - start;
                    for (SqlExecutionListener listener : active) {
                        runListenerQuietly(() -> listener.onError(ctx, error, elapsedNanos), "onError");
                    }
                }
            };
            Runnable closeAll = () -> {
                if (closed.compareAndSet(false, true)) {
                    try {
                        cursor.close();
                    } finally {
                        for (SqlExecutionListener listener : active) {
                            runListenerQuietly(() -> listener.onStreamClosed(ctx), "onStreamClosed");
                        }
                    }
                }
            };
            Stream<T> stream = StreamSupport.stream(
                    new CursorSpliterator<>(cursor, notifyError, eagerRelease ? cursor::close : null), false);
            return closeRegistrar.register(stream, closeAll);
        } catch (Throwable postError) {
            closeCursorQuietly(cursor, postError);
            throw postError;
        }
    }

    private static void closeCursorQuietly(RowCursor<?> cursor, Throwable primary) {
        try {
            cursor.close();
        } catch (Throwable closeErr) {
            if (closeErr != primary) {
                primary.addSuppressed(closeErr);
            }
        }
    }

    public <T> T observe(SqlStatement statement,
                         Supplier<T> action,
                         Function<T, SqlExecutionResult> resultMapper) {
        return observe(statement, false, -1, null, action, resultMapper);
    }

    public <T> T observe(SqlStatement statement,
                         SqlExecutionContext.@Nullable PaginationView page,
                         Supplier<T> action,
                         Function<T, SqlExecutionResult> resultMapper) {
        return observe(statement, false, -1, page, action, resultMapper);
    }

    public <T> T observeBatch(SqlStatement probeStatement,
                              int batchRows,
                              Supplier<T> action,
                              Function<T, SqlExecutionResult> resultMapper) {
        return observe(probeStatement, true, batchRows, null, action, resultMapper);
    }

    private <T> T observe(SqlStatement statement,
                          boolean batch,
                          int batchRows,
                          SqlExecutionContext.@Nullable PaginationView page,
                          Supplier<T> action,
                          Function<T, SqlExecutionResult> resultMapper) {
        if (listeners.isEmpty()) {
            return action.get();
        }
        List<SqlExecutionListener> active = orderedListeners();
        SqlExecutionContext ctx = new SqlExecutionContext(statement, batch, batchRows, clientName, page);
        for (SqlExecutionListener listener : active) {
            runListenerQuietly(() -> listener.beforeExecute(ctx), "beforeExecute");
        }
        long start = System.nanoTime();
        final T result;
        try {
            result = action.get();
        } catch (Throwable error) {
            long elapsedNanos = System.nanoTime() - start;
            for (SqlExecutionListener listener : active) {
                runListenerQuietly(() -> listener.onError(ctx, error, elapsedNanos), "onError");
            }
            throw error;
        }
        long elapsedNanos = System.nanoTime() - start;
        SqlExecutionResult summary = resultMapper.apply(result).withElapsedNanos(elapsedNanos);
        for (SqlExecutionListener listener : active) {
            runListenerQuietly(() -> listener.afterExecute(ctx, summary), "afterExecute");
        }
        return result;
    }

    private static void runListenerQuietly(Runnable action, String phase) {
        try {
            action.run();
        } catch (RuntimeException e) {
            log.warn("SqlExecutionListener {} failed; execution is not affected", phase, e);
        }
    }

    /**
     * 基于 Pull {@link RowCursor} 的单一 {@link Spliterator}：
     * 将游标推进/映射阶段与下游消费阶段物理隔离，零每行 Lambda 分配，并在非事务模式下于耗尽或异常时即时释放资源。
     */
    private static final class CursorSpliterator<T> implements Spliterator<T> {
        private final RowCursor<T> cursor;
        private final @Nullable Consumer<Throwable> errorReporter;
        private final @Nullable Runnable eagerClose;

        private CursorSpliterator(RowCursor<T> cursor,
                                  @Nullable Consumer<Throwable> errorReporter,
                                  @Nullable Runnable eagerClose) {
            this.cursor = cursor;
            this.errorReporter = errorReporter;
            this.eagerClose = eagerClose;
        }

        @Override
        public boolean tryAdvance(Consumer<? super T> action) {
            Objects.requireNonNull(action);
            final T row;
            try {
                if (!cursor.advance()) {
                    closeQuietly(eagerClose, null);
                    return false;
                }
                row = cursor.current();
            } catch (Throwable dbError) {
                if (errorReporter != null) {
                    errorReporter.accept(dbError);
                }
                closeQuietly(eagerClose, dbError);
                throw dbError;
            }
            try {
                action.accept(row);
                return true;
            } catch (Throwable bizError) {
                closeQuietly(eagerClose, bizError);
                throw bizError;
            }
        }

        @Override
        public void forEachRemaining(Consumer<? super T> action) {
            Objects.requireNonNull(action);
            while (true) {
                final T row;
                try {
                    if (!cursor.advance()) {
                        closeQuietly(eagerClose, null);
                        return;
                    }
                    row = cursor.current();
                } catch (Throwable dbError) {
                    if (errorReporter != null) {
                        errorReporter.accept(dbError);
                    }
                    closeQuietly(eagerClose, dbError);
                    throw dbError;
                }
                try {
                    action.accept(row);
                } catch (Throwable bizError) {
                    closeQuietly(eagerClose, bizError);
                    throw bizError;
                }
            }
        }

        @Override
        public @Nullable Spliterator<T> trySplit() {
            return null;
        }

        @Override
        public long estimateSize() {
            return Long.MAX_VALUE;
        }

        @Override
        public int characteristics() {
            return Spliterator.ORDERED;
        }

        private static void closeQuietly(@Nullable Runnable closeAction, @Nullable Throwable primary) {
            if (closeAction == null) {
                return;
            }
            try {
                closeAction.run();
            } catch (Throwable closeErr) {
                if (primary != null) {
                    if (closeErr != primary) {
                        primary.addSuppressed(closeErr);
                    }
                } else if (closeErr instanceof RuntimeException re) {
                    throw re;
                } else if (closeErr instanceof Error err) {
                    throw err;
                } else {
                    throw new RuntimeException(closeErr);
                }
            }
        }
    }
}
