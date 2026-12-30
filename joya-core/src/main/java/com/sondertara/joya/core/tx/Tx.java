package com.sondertara.joya.core.tx;

import com.sondertara.joya.core.DataOps;
import com.sondertara.joya.core.EntityOps;
import com.sondertara.joya.core.SqlOps;
import com.sondertara.joya.core.config.JoyaSettings;
import com.sondertara.joya.core.query.dsl.Query;

import java.util.function.Consumer;
import java.util.function.UnaryOperator;

/**
 * 事务句柄 —— <b>显式值，不是环境态</b>（不变量 I1）。
 *
 * <p>这是本架构相对 Spring 环境态最本质的区别：事务是一个可以传递的对象，
 * 而不是"线程上隐式的状态"。由此带来的收益：
 * <ul>
 *   <li>不存在自调用失效（同类方法互调丢失事务）</li>
 *   <li>不存在虚拟线程 / 线程池下的静默错乱与泄漏</li>
 *   <li>不存在"我以为在事务里"——在不在取决于你用的是不是 {@code Tx}</li>
 * </ul>
 *
 * <p>{@code Tx} 实现 {@link DataOps}：{@code tx.from(User.class)} / {@code tx.of(User.class)} / {@code tx.sql(...)} 与
 * {@code joya.from(...)} / {@code joya.of(...)} / {@code joya.sql(...)} 写法完全一致，只是 SQL 落在本事务的连接上。
 *
 * <p>重要约束：
 * <ul>
 *   <li>在 {@code joya.tx(tx -> ...)} 回调内必须调用 {@code tx} 而非外层 {@code joya}，否则语句将绕过当前显式事务；</li>
 *   <li>{@code Tx} 绑定创建它的所有者线程（不变量 I9），严禁跨线程传入 {@code ForkJoinPool} / 异步线程池并发使用。</li>
 * </ul>
 */
public interface Tx extends DataOps, AutoCloseable {

    /** 本事务上的统一查询视图。 */
    @Override
    <T> Query<T> from(Class<T> entityType);

    /** 本事务上的实体操作视图。 */
    @Override
    <T> EntityOps<T> of(Class<T> entityType);

    /** 本事务上的裸 SQL 视图。 */
    @Override
    SqlOps sql(String sql, Object... args);

    /**
     * 在当前事务上派生局部改写 {@link JoyaSettings} 的受限 {@link DataOps} 视图。
     *
     * <p>有意返回 {@link DataOps} 而非 {@link Tx}：派生视图共享当前事务的连接、状态与所有者线程守卫，
     * 但不暴露 {@link #commit()} / {@link #rollback()} / {@link #close()} 等生命周期控制方法，
     * 防止下游数据访问代码误终结事务；事务级控制请继续通过原 {@code Tx} 句柄调用。
     */
    @Override
    DataOps withSettings(UnaryOperator<JoyaSettings> customizer);

    /**
     * 保存点子事务：内层失败只回滚到保存点，<b>不</b>标记全局仅回滚，外层可继续并提交。
     * 支持保存点内再开保存点。
     */
    void savepoint(TxConsumer body);

    /**
     * 带返回值的保存点子事务：内层失败只回滚到保存点，<b>不</b>标记全局仅回滚，外层可继续并提交。
     */
    <R> R savepointCall(TxCallback<R> body);

    /**
     * 注册提交成功后执行的回调（如发送消息）。必须在事务仍处于活跃状态时注册；
     * 回调异常只记录日志，不影响已提交的数据。
     */
    void afterCommit(Runnable callback);

    /**
     * 注册事务结束后执行的回调（无论提交还是回滚，恰好一次）。必须在事务仍处于活跃状态时注册；
     * 若开启了死锁重试（{@link TxStarter#retryOnDeadlock}），仅在最终尝试结束时触发该尝试上注册的回调。
     */
    void afterCompletion(Consumer<TxOutcome> callback);

    // ===== 生命周期 =====

    void commit();

    void rollback();

    /**
     * 标记仅回滚（不变量 I7）：毒化当前事务句柄，确保后续任何代码路径（包括 {@code joya.tx(...)} /
     * {@code joya.txCall(...)} 结尾自动触发的 {@code commit()} 或显式调用 {@link #commit()}）均拒绝提交、
     * 转为物理回滚并抛出 {@link UnexpectedRollbackException}。
     *
     * <p>若要在独立事务中主动放弃修改且不抛异常退出：在 {@code joya.tx(...)} 回调内请显式调用 {@link #rollback()}；
     * 在 {@link TxStarter#begin()} 手动模式下请直接跳过 {@link #commit()} 退出 {@code try-with-resources}。
     * 注意在 Spring 接入外层 {@code @Transactional} 的加入事务中，调用 {@link #rollback()} 仍会连带将外层事务标为仅回滚。
     */
    void setRollbackOnly();

    boolean isRollbackOnly();

    /** 结束事务并归还连接；未提交的部分一律回滚。幂等。 */
    @Override
    void close();
}
