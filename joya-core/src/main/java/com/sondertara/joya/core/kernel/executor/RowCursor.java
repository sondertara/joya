package com.sondertara.joya.core.kernel.executor;

import org.jspecify.annotations.Nullable;

/**
 * 极简 Pull 游标端口：将“游标推进与行映射（数据库域）”与“消费端流式遍历（业务域）”物理分离。
 *
 * <p>执行器（{@link Executor}）只产出游标，不感知 {@link java.util.stream.Stream} 或执行观测器；
 * 外围观测与流式管线在游标之上组装单一 {@link java.util.stream.Stream} 与单一关闭生命周期。
 *
 * @param <T> 行映射目标类型
 */
public interface RowCursor<T> extends AutoCloseable {

    /**
     * 推进游标至下一行并完成映射；若已到达结果集末尾返回 {@code false}。
     */
    boolean advance();

    /**
     * 返回最近一次 {@link #advance()} 返回 {@code true} 时映射得到的当前行（允许为 {@code null}）。
     */
    @Nullable T current();

    /**
     * 幂等释放底层游标与连接资源（不抛受检异常）。
     */
    @Override
    void close();
}
