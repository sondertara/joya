package com.sondertara.joya.core.query.dsl;

import com.sondertara.joya.core.kernel.ExecutionKernel;
import com.sondertara.joya.core.kernel.PageSlice;
import com.sondertara.joya.core.kernel.executor.RowMapper;
import com.sondertara.joya.core.kernel.executor.SingleColumnRowMapper;
import com.sondertara.joya.core.kernel.statement.AstStatement;
import com.sondertara.joya.core.kernel.statement.SqlNode;
import com.sondertara.joya.core.kernel.statement.SqlNodes;
import com.sondertara.joya.core.query.PageResult;
import com.sondertara.joya.core.query.TableScope;
import com.sondertara.joya.core.query.pagination.PageRequest;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.stream.Stream;

/**
 * 无状态查询执行器：直接向 {@link ExecutionKernel} 提交结构化 {@link AstStatement}，完成单趟编译、分页数学与结果映射。
 */
final class QueryExecutor {

    private static final List<SqlNode> EXISTS_PROJECTION = List.of(SqlNodes.raw("1"));

    private QueryExecutor() {
    }

    static <V> List<V> executeList(@Nullable ExecutionKernel kernel, QuerySpec<?> spec, Projection<V> projection) {
        ExecutionKernel target = requireKernel(kernel);
        TableScope scope = resolveScope(spec, projection, target);
        AstStatement stmt = QueryAstBuilder.buildSelectAst(spec, projection.nodes(), true, scope, target);
        if (spec.limit() != null) {
            long start = spec.offset() == null ? 0L : spec.offset();
            return target.queryLimit(stmt, mapper(target, projection), start, spec.limit());
        }
        return target.queryList(stmt, mapper(target, projection));
    }

    static <V> Optional<V> executeOne(@Nullable ExecutionKernel kernel, QuerySpec<?> spec, Projection<V> projection) {
        ExecutionKernel target = requireKernel(kernel);
        TableScope scope = resolveScope(spec, projection, target);
        AstStatement stmt = QueryAstBuilder.buildSelectAst(spec, projection.nodes(), true, scope, target);
        if (spec.limit() != null) {
            long start = spec.offset() == null ? 0L : spec.offset();
            List<V> rows = target.queryLimit(stmt, mapper(target, projection), start,
                    Math.min(spec.limit(), 2));
            if (rows.isEmpty()) {
                return Optional.empty();
            }
            if (spec.limit() > 1 && rows.size() > 1) {
                throw new IllegalStateException("Expected at most 1 row, but query returned multiple rows");
            }
            return Optional.ofNullable(rows.get(0));
        }
        return Optional.ofNullable(target.queryOne(stmt, mapper(target, projection)));
    }

    static <V> Optional<V> executeFirst(@Nullable ExecutionKernel kernel, QuerySpec<?> spec, Projection<V> projection) {
        ExecutionKernel target = requireKernel(kernel);
        TableScope scope = resolveScope(spec, projection, target);
        AstStatement stmt = QueryAstBuilder.buildSelectAst(spec, projection.nodes(), true, scope, target);
        long start = spec.offset() == null ? 0L : spec.offset();
        List<V> rows = target.queryLimit(stmt, mapper(target, projection), start, 1L);
        return rows.isEmpty() ? Optional.empty() : Optional.ofNullable(rows.get(0));
    }

    static <V> Stream<V> executeStream(@Nullable ExecutionKernel kernel, QuerySpec<?> spec, Projection<V> projection) {
        ExecutionKernel target = requireKernel(kernel);
        TableScope scope = resolveScope(spec, projection, target);
        AstStatement stmt = QueryAstBuilder.buildSelectAst(spec, projection.nodes(), true, scope, target);
        if (spec.limit() != null) {
            long start = spec.offset() == null ? 0L : spec.offset();
            return target.queryStream(stmt, mapper(target, projection), start, spec.limit());
        }
        return target.queryStream(stmt, mapper(target, projection));
    }

    static <V> PageResult<V> executePage(@Nullable ExecutionKernel kernel, QuerySpec<?> spec,
                                         PageRequest page, Projection<V> projection) {
        Objects.requireNonNull(page, "page must not be null");
        ExecutionKernel target = requireKernel(kernel);
        TableScope scope = resolveScope(spec, projection, target);
        AstStatement dataStmt = QueryAstBuilder.buildSelectAst(spec, projection.nodes(), true, scope, target);
        if (!page.needTotal()) {
            long baseOffset = spec.offset() == null ? 0L : spec.offset();
            long pageRelOffset = page.offset();
            long effectiveOffset = Math.addExact(baseOffset, pageRelOffset);
            long requested = (long) page.size() + 1L;
            long effectiveLimit = spec.limit() == null
                    ? requested
                    : Math.min(requested, Math.max(0L, spec.limit() - pageRelOffset));
            List<V> fetched = effectiveLimit <= 0L
                    ? List.of()
                    : target.queryLimit(dataStmt, mapper(target, projection), effectiveOffset, effectiveLimit);
            boolean hasNext = fetched.size() > page.size();
            List<V> rows = hasNext
                    ? new ArrayList<>(fetched.subList(0, page.size()))
                    : fetched;
            return PageResult.of(rows, -1L, page.page(), page.size(), hasNext);
        }
        if (spec.limit() != null || spec.offset() != null) {
            long total = count(target, spec, projection.nodes(), projection.aggregate(), scope);
            long pageRelOffset = page.offset();
            if (total <= 0L || pageRelOffset >= total) {
                return PageResult.of(List.of(), total, page.page(), page.size());
            }
            long baseOffset = spec.offset() == null ? 0L : spec.offset();
            long effectiveOffset = Math.addExact(baseOffset, pageRelOffset);
            long effectiveLimit = spec.limit() == null
                    ? page.size()
                    : Math.min((long) page.size(), Math.max(0L, spec.limit() - pageRelOffset));
            List<V> rows = effectiveLimit <= 0L
                    ? List.of()
                    : target.queryLimit(dataStmt, mapper(target, projection), effectiveOffset, effectiveLimit);
            return PageResult.of(rows, total, page.page(), page.size());
        }
        AstStatement countStmt = QueryAstBuilder.buildCountAst(
                spec, projection.nodes(), projection.aggregate(), scope, target);
        PageSlice<V> slice = target.queryPage(
                dataStmt, countStmt, mapper(target, projection), page.offset(), page.size());
        return PageResult.of(slice.rows(), slice.total(), page.page(), page.size());
    }

    static long count(@Nullable ExecutionKernel kernel, QuerySpec<?> spec,
                      List<SqlNode> projectionNodes, boolean hasAggregate, TableScope scope) {
        ExecutionKernel target = requireKernel(kernel);
        if (spec.limit() != null && spec.limit() <= 0L) {
            return 0L;
        }
        AstStatement countStmt = QueryAstBuilder.buildCountAst(spec, projectionNodes, hasAggregate, scope, target);
        Long total = target.query(countStmt, new SingleColumnRowMapper<>(Long.class));
        long rawTotal = total == null ? 0L : total;
        if (spec.offset() != null && spec.offset() > 0L) {
            rawTotal = Math.max(0L, rawTotal - spec.offset());
        }
        if (spec.limit() != null) {
            rawTotal = Math.min(rawTotal, spec.limit());
        }
        return rawTotal;
    }

    static boolean exists(@Nullable ExecutionKernel kernel, QuerySpec<?> spec) {
        ExecutionKernel target = requireKernel(kernel);
        if (spec.limit() != null && spec.limit() <= 0L) {
            return false;
        }
        TableScope scope = QueryAstBuilder.tableScope(spec, target);
        AstStatement stmt = QueryAstBuilder.buildSelectAst(spec, EXISTS_PROJECTION,
                spec.offset() != null && spec.offset() > 0L, scope, target);
        long start = spec.offset() == null ? 0L : spec.offset();
        List<Integer> rows = target.queryLimit(stmt,
                new SingleColumnRowMapper<>(Integer.class), start, 1L);
        return !rows.isEmpty();
    }

    private static TableScope resolveScope(QuerySpec<?> spec, Projection<?> projection, ExecutionKernel kernel) {
        return projection.scope() != null ? projection.scope() : QueryAstBuilder.tableScope(spec, kernel);
    }

    private static <V> RowMapper<V> mapper(ExecutionKernel kernel, Projection<V> projection) {
        if (projection.mapper() != null) {
            return projection.mapper();
        }
        if (!projection.columnReaders().isEmpty()) {
            return kernel.mapperFor(
                    projection.resultType(), projection.resultClass(), projection.columnReaders());
        }
        return kernel.mapperFor(projection.resultType(), projection.resultClass());
    }

    private static ExecutionKernel requireKernel(@Nullable ExecutionKernel kernel) {
        if (kernel == null) {
            throw new IllegalStateException(
                    "Query was created offline via Query.of(...) and is not bound to a JoyaClient or Tx");
        }
        return kernel;
    }
}
