package com.sondertara.joya.core.query.dsl;

import com.sondertara.joya.core.kernel.ExecutionKernel;
import com.sondertara.joya.core.kernel.statement.AstStatement;
import com.sondertara.joya.core.kernel.support.Internal;

import java.util.Objects;

/**
 * {@link Query} 的跨包内部装配桥接（仅限框架内部 {@code DataOpsSupport} / {@code EntityFinder} 与内核测试使用）。
 *
 * <p>将 {@link ExecutionKernel} 绑定与内部 {@link AstStatement} 检视移出 {@link Query} 公开 API，
 * 避免业务代码绕过 {@code DataOps} 门面直接耦合内核。
 */
@Internal
public final class Queries {

    private Queries() {
    }

    /** 创建绑定至目标 {@link ExecutionKernel} 的在线查询实例（严禁传 {@code null} 内核）。 */
    public static <T> Query<T> create(ExecutionKernel kernel, Class<T> rootType) {
        Objects.requireNonNull(kernel, "kernel must not be null");
        Objects.requireNonNull(rootType, "rootType must not be null");
        return new Query<>(new QuerySpec<>(rootType), kernel);
    }

    /** 将已有查询（含离线 {@link Query#of(Class)} 模板）重绑定至目标 {@link ExecutionKernel}，返回互不污染的新副本。 */
    public static <T> Query<T> bind(Query<T> query, ExecutionKernel kernel) {
        Objects.requireNonNull(query, "query must not be null");
        Objects.requireNonNull(kernel, "kernel must not be null");
        return query.rebind(kernel);
    }

    /** 构建未渲染的内部 {@link AstStatement}（默认查询主表全部列；供框架内核与测试检视内部 AST）。 */
    public static AstStatement toAstStatement(Query<?> query) {
        Objects.requireNonNull(query, "query must not be null");
        return query.toAstStatementInternal();
    }

    /** 构建未渲染的内部 {@link AstStatement}（按目标投影类自动推列；供框架内核与测试检视内部 AST）。 */
    public static AstStatement toAstStatement(Query<?> query, Class<?> projectionType) {
        Objects.requireNonNull(query, "query must not be null");
        Objects.requireNonNull(projectionType, "projectionType must not be null");
        return query.toAstStatementInternal(projectionType);
    }
}
