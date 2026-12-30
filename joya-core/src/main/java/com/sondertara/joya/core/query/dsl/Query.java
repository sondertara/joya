package com.sondertara.joya.core.query.dsl;

import com.sondertara.joya.core.function.IGetter;
import com.sondertara.joya.core.kernel.ExecutionKernel;
import com.sondertara.joya.core.kernel.statement.AstStatement;
import com.sondertara.joya.core.kernel.statement.LockMode;
import com.sondertara.joya.core.kernel.statement.SqlNode;
import com.sondertara.joya.core.kernel.statement.SqlNodes;
import com.sondertara.joya.core.kernel.statement.SqlStatement;
import com.sondertara.joya.core.query.ColumnMetaProvider;
import com.sondertara.joya.core.query.PageResult;
import com.sondertara.joya.core.query.TableScope;
import com.sondertara.joya.core.query.criterion.WhereCriterion;
import com.sondertara.joya.core.query.pagination.PageRequest;
import com.sondertara.joya.core.query.pagination.SortCondition;
import com.sondertara.joya.core.query.pagination.SortDirection;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.UnaryOperator;
import java.util.stream.Stream;

/**
 * 统一类型安全查询流（三段式：{@code from(T)} → 行级子句 → 可选 {@code select(...)} → 终结方法）。
 *
 * <ul>
 *   <li>构建期仅收集持有 {@link ColumnMetaProvider} 的惰性结构，子句顺序完全正交（{@code where} 可写在 {@code join} 之前）。</li>
 *   <li>行级子句链（{@code join}/{@code where}/{@code orderBy}/{@code limit} 等）原地追加到当前实例；
 *       需要从同一基准查询派生多个独立查询时请调用 {@link #copy()} 或经 {@code db.from(query)} 绑定（均返回互不污染的副本）；
 *       调用 {@code select(...)} 会自动拷贝当前行级快照。</li>
 *   <li>未写 {@code select}：终结方法直接返回主表实体 {@code T}，或按目标类 {@code Class<V>} 字段名自动推列。</li>
 *   <li>写了 {@code select}：返回 {@link Select1}..{@link Select8} / {@link SelectN}，支持单列直接取值、
 *       {@code list(X.class)} 按名字装回实体/JavaBean、{@code list(X::new)} 按位置构造 Record/VO（内置 {@code RecordOrderVerifier} 防同类型列顺序颠倒）。</li>
 *   <li>分页参数统一为 <b>0-based</b>（{@code PageRequest.of(0, 10)} 为首页）；聚合与列别名工厂见 {@link Exprs}。</li>
 * </ul>
 *
 * @param <T> 主表实体类型
 */
public final class Query<T> implements QueryScope {

    private final QuerySpec<T> spec;
    private final @Nullable ExecutionKernel kernel;

    Query(QuerySpec<T> spec, @Nullable ExecutionKernel kernel) {
        this.spec = Objects.requireNonNull(spec, "spec must not be null");
        this.kernel = kernel;
    }

    /**
     * 离线创建查询构建器（不绑定数据源，可用于构造查询模板经 {@code db.from(query)} 执行，或检视 {@link #toSqlStatement()}）。
     */
    public static <T> Query<T> of(Class<T> rootType) {
        Objects.requireNonNull(rootType, "rootType must not be null");
        return new Query<>(new QuerySpec<>(rootType), null);
    }

    /**
     * 深拷贝当前查询子句状态并保留绑定上下文，返回互不污染的新 {@link Query} 实例。
     */
    public Query<T> copy() {
        return new Query<>(spec.copy(), kernel);
    }

    /** 包内重绑定入口（经 {@link Queries#bind} 供 {@code DataOps#from(Query)} 调用，不暴露内部内核到公开 DSL）。 */
    Query<T> rebind(ExecutionKernel targetKernel) {
        Objects.requireNonNull(targetKernel, "targetKernel must not be null");
        return new Query<>(spec.copy(), targetKernel);
    }

    @Override
    public Class<T> rootType() {
        return spec.rootType();
    }

    TableScope tableScope() {
        return QueryAstBuilder.tableScope(spec, kernel);
    }

    // ===== 1. 行级子句（全部返回 Query<T>，可任意顺序组合） =====

    public <L, R> Query<T> join(IGetter<L, ?> left, IGetter<R, ?> right) {
        spec.joinCriterion().join(left, right);
        return this;
    }

    public <L, R> Query<T> join(IGetter<L, ?> left, IGetter<R, ?> right, String alias) {
        spec.joinCriterion().join(left, right, alias);
        return this;
    }

    public <L, R> Query<T> join(IGetter<L, ?> left, IGetter<R, ?> right, UnaryOperator<WhereCriterion> onCondition) {
        spec.joinCriterion().join(left, right, onCondition);
        return this;
    }

    public <L, R> Query<T> join(
            IGetter<L, ?> left, IGetter<R, ?> right, String alias, UnaryOperator<WhereCriterion> onCondition) {
        spec.joinCriterion().join(left, right, alias, onCondition);
        return this;
    }

    public <L, R> Query<T> leftJoin(IGetter<L, ?> left, IGetter<R, ?> right) {
        spec.joinCriterion().leftJoin(left, right);
        return this;
    }

    public <L, R> Query<T> leftJoin(IGetter<L, ?> left, IGetter<R, ?> right, String alias) {
        spec.joinCriterion().leftJoin(left, right, alias);
        return this;
    }

    public <L, R> Query<T> leftJoin(IGetter<L, ?> left, IGetter<R, ?> right, UnaryOperator<WhereCriterion> onCondition) {
        spec.joinCriterion().leftJoin(left, right, onCondition);
        return this;
    }

    public <L, R> Query<T> leftJoin(
            IGetter<L, ?> left, IGetter<R, ?> right, String alias, UnaryOperator<WhereCriterion> onCondition) {
        spec.joinCriterion().leftJoin(left, right, alias, onCondition);
        return this;
    }

    public <L, R> Query<T> rightJoin(IGetter<L, ?> left, IGetter<R, ?> right) {
        spec.joinCriterion().rightJoin(left, right);
        return this;
    }

    public <L, R> Query<T> rightJoin(IGetter<L, ?> left, IGetter<R, ?> right, String alias) {
        spec.joinCriterion().rightJoin(left, right, alias);
        return this;
    }

    public <L, R> Query<T> rightJoin(IGetter<L, ?> left, IGetter<R, ?> right, UnaryOperator<WhereCriterion> onCondition) {
        spec.joinCriterion().rightJoin(left, right, onCondition);
        return this;
    }

    public <L, R> Query<T> rightJoin(
            IGetter<L, ?> left, IGetter<R, ?> right, String alias, UnaryOperator<WhereCriterion> onCondition) {
        spec.joinCriterion().rightJoin(left, right, alias, onCondition);
        return this;
    }

    @Override
    public Query<T> where(UnaryOperator<WhereCriterion> condition) {
        Objects.requireNonNull(condition, "where condition must not be null");
        spec.whereCriterion().and(condition);
        return this;
    }

    public Query<T> where(WhereCriterion criterion) {
        Objects.requireNonNull(criterion, "criterion must not be null");
        if (!criterion.isEmpty()) {
            spec.whereCriterion().and(w -> criterion.copy());
        }
        return this;
    }

    public <E1> Query<T> groupBy(IGetter<E1, ?> c1) {
        spec.groupByColumns().add(ColumnMetaProvider.fromGetter(Objects.requireNonNull(c1)));
        return this;
    }

    public <E1, E2> Query<T> groupBy(IGetter<E1, ?> c1, IGetter<E2, ?> c2) {
        return groupBy(c1).groupBy(c2);
    }

    public <E1, E2, E3> Query<T> groupBy(IGetter<E1, ?> c1, IGetter<E2, ?> c2, IGetter<E3, ?> c3) {
        return groupBy(c1).groupBy(c2).groupBy(c3);
    }

    public <E1, E2, E3, E4> Query<T> groupBy(
            IGetter<E1, ?> c1, IGetter<E2, ?> c2, IGetter<E3, ?> c3, IGetter<E4, ?> c4) {
        return groupBy(c1).groupBy(c2).groupBy(c3).groupBy(c4);
    }

    public <E1, E2, E3, E4, E5> Query<T> groupBy(
            IGetter<E1, ?> c1, IGetter<E2, ?> c2, IGetter<E3, ?> c3, IGetter<E4, ?> c4, IGetter<E5, ?> c5) {
        return groupBy(c1, c2, c3, c4).groupBy(c5);
    }

    public <E1, E2, E3, E4, E5, E6> Query<T> groupBy(
            IGetter<E1, ?> c1, IGetter<E2, ?> c2, IGetter<E3, ?> c3,
            IGetter<E4, ?> c4, IGetter<E5, ?> c5, IGetter<E6, ?> c6) {
        return groupBy(c1, c2, c3, c4).groupBy(c5, c6);
    }

    public <E1, E2, E3, E4, E5, E6, E7> Query<T> groupBy(
            IGetter<E1, ?> c1, IGetter<E2, ?> c2, IGetter<E3, ?> c3, IGetter<E4, ?> c4,
            IGetter<E5, ?> c5, IGetter<E6, ?> c6, IGetter<E7, ?> c7) {
        return groupBy(c1, c2, c3, c4).groupBy(c5, c6, c7);
    }

    public <E1, E2, E3, E4, E5, E6, E7, E8> Query<T> groupBy(
            IGetter<E1, ?> c1, IGetter<E2, ?> c2, IGetter<E3, ?> c3, IGetter<E4, ?> c4,
            IGetter<E5, ?> c5, IGetter<E6, ?> c6, IGetter<E7, ?> c7, IGetter<E8, ?> c8) {
        return groupBy(c1, c2, c3, c4).groupBy(c5, c6, c7, c8);
    }

    @SafeVarargs
    public final <E> Query<T> groupBy(IGetter<E, ?>... columns) {
        if (columns != null) {
            for (IGetter<E, ?> column : columns) {
                if (column != null) {
                    spec.groupByColumns().add(ColumnMetaProvider.fromGetter(column));
                }
            }
        }
        return this;
    }

    public Query<T> having(UnaryOperator<WhereCriterion> condition) {
        Objects.requireNonNull(condition, "having condition must not be null");
        spec.havingCriterion().and(condition);
        return this;
    }

    public <E> Query<T> orderByAsc(IGetter<E, ?> column) {
        return orderBy(column, SortDirection.ASC);
    }

    public <E> Query<T> orderByDesc(IGetter<E, ?> column) {
        return orderBy(column, SortDirection.DESC);
    }

    public <E> Query<T> orderBy(IGetter<E, ?> column, SortDirection direction) {
        Objects.requireNonNull(column, "orderBy column must not be null");
        Objects.requireNonNull(direction, "orderBy direction must not be null");
        spec.orderSpecs().add(new QuerySpec.OrderSpec(ColumnMetaProvider.fromGetter(column), direction));
        return this;
    }

    @Override
    public Query<T> orderBy(SortCondition... sorts) {
        if (sorts != null) {
            for (SortCondition sort : sorts) {
                if (sort == null) {
                    continue;
                }
                ColumnMetaProvider provider = ColumnMetaProvider.fromName(sort.getField());
                SortDirection dir = sort.getDirection() == null ? SortDirection.ASC : sort.getDirection();
                spec.orderSpecs().add(new QuerySpec.OrderSpec(provider, dir));
            }
        }
        return this;
    }

    public Query<T> limit(int n) {
        return limit(0, n);
    }

    public Query<T> limit(int offset, int n) {
        if (offset < 0) {
            throw new IllegalArgumentException("offset must be >= 0: " + offset);
        }
        if (n <= 0) {
            throw new IllegalArgumentException("limit count must be > 0: " + n);
        }
        spec.limit(offset, n);
        return this;
    }

    public Query<T> distinct() {
        spec.distinct(true);
        return this;
    }

    /** 追加悲观排他行锁（{@code FOR UPDATE}）。 */
    public Query<T> forUpdate() {
        spec.lockMode(LockMode.FOR_UPDATE);
        return this;
    }

    /** 追加不等待悲观排他行锁（{@code FOR UPDATE NOWAIT}）。 */
    public Query<T> forUpdateNoWait() {
        spec.lockMode(LockMode.FOR_UPDATE_NOWAIT);
        return this;
    }

    /** 追加跳过已锁定行的悲观排他行锁（{@code FOR UPDATE SKIP LOCKED}）。 */
    public Query<T> forUpdateSkipLocked() {
        spec.lockMode(LockMode.FOR_UPDATE_SKIP_LOCKED);
        return this;
    }

    /** 应用外部查询扩展（例如动态过滤条件适配器 {@code PageQueryParams.of(param)}）。 */
    public Query<T> apply(QueryCustomizer customizer) {
        Objects.requireNonNull(customizer, "customizer must not be null");
        customizer.customize(this);
        return this;
    }

    @Override
    public String resolveColumn(String fieldOrColumn) {
        return tableScope().resolveIdentifier(fieldOrColumn);
    }

    // ===== 2. 投影切换（进入只含终结方法的 Select1..8 / SelectN） =====

    public <E1, A> Select1<A> select(IGetter<E1, A> c1) {
        return new Select1<>(copy(), c1);
    }

    public <E1, A, E2, B> Select2<A, B> select(IGetter<E1, A> c1, IGetter<E2, B> c2) {
        return new Select2<>(copy(), c1, c2);
    }

    public <E1, A, E2, B, E3, C> Select3<A, B, C> select(
            IGetter<E1, A> c1, IGetter<E2, B> c2, IGetter<E3, C> c3) {
        return new Select3<>(copy(), c1, c2, c3);
    }

    public <E1, A, E2, B, E3, C, E4, D> Select4<A, B, C, D> select(
            IGetter<E1, A> c1, IGetter<E2, B> c2, IGetter<E3, C> c3, IGetter<E4, D> c4) {
        return new Select4<>(copy(), c1, c2, c3, c4);
    }

    public <E1, A, E2, B, E3, C, E4, D, E5, E> Select5<A, B, C, D, E> select(
            IGetter<E1, A> c1, IGetter<E2, B> c2, IGetter<E3, C> c3, IGetter<E4, D> c4, IGetter<E5, E> c5) {
        return new Select5<>(copy(), c1, c2, c3, c4, c5);
    }

    public <E1, A, E2, B, E3, C, E4, D, E5, E, E6, F> Select6<A, B, C, D, E, F> select(
            IGetter<E1, A> c1, IGetter<E2, B> c2, IGetter<E3, C> c3,
            IGetter<E4, D> c4, IGetter<E5, E> c5, IGetter<E6, F> c6) {
        return new Select6<>(copy(), c1, c2, c3, c4, c5, c6);
    }

    public <E1, A, E2, B, E3, C, E4, D, E5, E, E6, F, E7, G> Select7<A, B, C, D, E, F, G> select(
            IGetter<E1, A> c1, IGetter<E2, B> c2, IGetter<E3, C> c3,
            IGetter<E4, D> c4, IGetter<E5, E> c5, IGetter<E6, F> c6, IGetter<E7, G> c7) {
        return new Select7<>(copy(), c1, c2, c3, c4, c5, c6, c7);
    }

    public <E1, A, E2, B, E3, C, E4, D, E5, E, E6, F, E7, G, E8, H> Select8<A, B, C, D, E, F, G, H> select(
            IGetter<E1, A> c1, IGetter<E2, B> c2, IGetter<E3, C> c3, IGetter<E4, D> c4,
            IGetter<E5, E> c5, IGetter<E6, F> c6, IGetter<E7, G> c7, IGetter<E8, H> c8) {
        return new Select8<>(copy(), c1, c2, c3, c4, c5, c6, c7, c8);
    }

    public <E1, E2, E3, E4, E5, E6, E7, E8, E9> SelectN select(
            IGetter<E1, ?> c1, IGetter<E2, ?> c2, IGetter<E3, ?> c3, IGetter<E4, ?> c4, IGetter<E5, ?> c5,
            IGetter<E6, ?> c6, IGetter<E7, ?> c7, IGetter<E8, ?> c8, IGetter<E9, ?> c9) {
        return new SelectN(copy(), List.of(c1, c2, c3, c4, c5, c6, c7, c8, c9));
    }

    public <E1, E2, E3, E4, E5, E6, E7, E8, E9, E10> SelectN select(
            IGetter<E1, ?> c1, IGetter<E2, ?> c2, IGetter<E3, ?> c3, IGetter<E4, ?> c4, IGetter<E5, ?> c5,
            IGetter<E6, ?> c6, IGetter<E7, ?> c7, IGetter<E8, ?> c8, IGetter<E9, ?> c9, IGetter<E10, ?> c10) {
        return new SelectN(copy(), List.of(c1, c2, c3, c4, c5, c6, c7, c8, c9, c10));
    }

    public <E1, E2, E3, E4, E5, E6, E7, E8, E9, E10, E11> SelectN select(
            IGetter<E1, ?> c1, IGetter<E2, ?> c2, IGetter<E3, ?> c3, IGetter<E4, ?> c4, IGetter<E5, ?> c5,
            IGetter<E6, ?> c6, IGetter<E7, ?> c7, IGetter<E8, ?> c8, IGetter<E9, ?> c9, IGetter<E10, ?> c10,
            IGetter<E11, ?> c11) {
        return new SelectN(copy(), List.of(c1, c2, c3, c4, c5, c6, c7, c8, c9, c10, c11));
    }

    public <E1, E2, E3, E4, E5, E6, E7, E8, E9, E10, E11, E12> SelectN select(
            IGetter<E1, ?> c1, IGetter<E2, ?> c2, IGetter<E3, ?> c3, IGetter<E4, ?> c4, IGetter<E5, ?> c5,
            IGetter<E6, ?> c6, IGetter<E7, ?> c7, IGetter<E8, ?> c8, IGetter<E9, ?> c9, IGetter<E10, ?> c10,
            IGetter<E11, ?> c11, IGetter<E12, ?> c12) {
        return new SelectN(copy(), List.of(c1, c2, c3, c4, c5, c6, c7, c8, c9, c10, c11, c12));
    }

    @SafeVarargs
    public final <E> SelectN select(IGetter<E, ?>... columns) {
        if (columns == null || columns.length == 0) {
            throw new IllegalArgumentException("select columns must not be empty");
        }
        List<IGetter<?, ?>> list = new ArrayList<>(columns.length);
        for (IGetter<E, ?> col : columns) {
            list.add(Objects.requireNonNull(col, "select column must not be null"));
        }
        return new SelectN(copy(), list);
    }

    // ===== 3. 终结方法（未写 select 时直接可用） =====

    /** 查询主表实体列表（联表时只查主表列）。 */
    public List<T> list() {
        return QueryExecutor.executeList(kernel, spec, Projections.entity(rootType(), tableScope()));
    }

    /** 查询并按目标类型字段名自动推列映射。 */
    public <V> List<V> list(Class<V> type) {
        return QueryExecutor.executeList(kernel, spec, Projections.auto(type, tableScope()));
    }

    /** 严格单行查询：0 行返回 empty，多于 1 行抛 {@link IllegalStateException}。 */
    public Optional<T> one() {
        return QueryExecutor.executeOne(kernel, spec, Projections.entity(rootType(), tableScope()));
    }

    public <V> Optional<V> one(Class<V> type) {
        return QueryExecutor.executeOne(kernel, spec, Projections.auto(type, tableScope()));
    }

    /** 取首行（自动应用 LIMIT 1）。 */
    public Optional<T> first() {
        return QueryExecutor.executeFirst(kernel, spec, Projections.entity(rootType(), tableScope()));
    }

    public <V> Optional<V> first(Class<V> type) {
        return QueryExecutor.executeFirst(kernel, spec, Projections.auto(type, tableScope()));
    }

    /** 流式读取（调用方必须使用 try-with-resources 关闭返回的 Stream）。 */
    public Stream<T> stream() {
        return QueryExecutor.executeStream(kernel, spec, Projections.entity(rootType(), tableScope()));
    }

    public <V> Stream<V> stream(Class<V> type) {
        return QueryExecutor.executeStream(kernel, spec, Projections.auto(type, tableScope()));
    }

    /** 分页查询（自动执行 COUNT + 方言分页）。 */
    public PageResult<T> page(PageRequest page) {
        return QueryExecutor.executePage(kernel, spec, page, Projections.entity(rootType(), tableScope()));
    }

    public <V> PageResult<V> page(Class<V> type, PageRequest page) {
        return QueryExecutor.executePage(kernel, spec, page, Projections.auto(type, tableScope()));
    }

    // ===== 4. 聚合终结方法 =====

    public long count() {
        TableScope scope = tableScope();
        List<SqlNode> nodes = spec.distinct()
                ? Projections.entity(rootType(), scope).nodes()
                : List.of(SqlNodes.raw("1"));
        return QueryExecutor.count(kernel, spec, nodes, false, scope);
    }

    public boolean exists() {
        return QueryExecutor.exists(kernel, spec);
    }

    public <E, R> Optional<R> max(IGetter<E, R> column) {
        return select(Exprs.max(column)).one();
    }

    public <E, R> Optional<R> min(IGetter<E, R> column) {
        return select(Exprs.min(column)).one();
    }

    public <E, N extends Number> Optional<N> sum(IGetter<E, N> column) {
        return select(Exprs.sum(column)).one();
    }

    public <E, S extends Number> Optional<S> sum(IGetter<E, ? extends Number> column, Class<S> resultType) {
        return select(Exprs.sum(column, resultType)).one();
    }

    public <E> Optional<Long> sumAsLong(IGetter<E, ? extends Number> column) {
        return select(Exprs.sumAsLong(column)).one();
    }

    public <E> Optional<java.math.BigDecimal> sumAsDecimal(IGetter<E, ? extends Number> column) {
        return select(Exprs.sumAsDecimal(column)).one();
    }

    public <E> Optional<Double> avg(IGetter<E, ? extends Number> column) {
        return select(Exprs.avg(column)).one();
    }

    /** 离线编译为不可变物理 {@link SqlStatement}（默认查询主表全部列）。 */
    public SqlStatement toSqlStatement() {
        return QueryAstBuilder.renderOffline(toAstStatementInternal(), kernel);
    }

    public SqlStatement toSqlStatement(Class<?> type) {
        return QueryAstBuilder.renderOffline(toAstStatementInternal(type), kernel);
    }

    // ===== 包内桥接：Select1..SelectN 与 Queries 使用 =====

    AstStatement toAstStatementInternal() {
        return buildAstStatement(Projections.entity(rootType(), tableScope()));
    }

    AstStatement toAstStatementInternal(Class<?> type) {
        return buildAstStatement(Projections.auto(type, tableScope()));
    }

    AstStatement buildAstStatement(Projection<?> projection) {
        TableScope scope = projection.scope() != null ? projection.scope() : tableScope();
        return QueryAstBuilder.buildSelectAst(spec, projection.nodes(), true, scope, kernel);
    }

    SqlStatement renderStatement(Projection<?> projection) {
        return QueryAstBuilder.renderOffline(buildAstStatement(projection), kernel);
    }

    <V> List<V> executeList(Projection<V> projection) {
        return QueryExecutor.executeList(kernel, spec, projection);
    }

    <V> Optional<V> executeOne(Projection<V> projection) {
        return QueryExecutor.executeOne(kernel, spec, projection);
    }

    <V> Optional<V> executeFirst(Projection<V> projection) {
        return QueryExecutor.executeFirst(kernel, spec, projection);
    }

    <V> Stream<V> executeStream(Projection<V> projection) {
        return QueryExecutor.executeStream(kernel, spec, projection);
    }

    <V> PageResult<V> executePage(PageRequest page, Projection<V> projection) {
        return QueryExecutor.executePage(kernel, spec, page, projection);
    }
}
