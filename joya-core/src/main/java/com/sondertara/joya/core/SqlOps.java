package com.sondertara.joya.core;

import com.sondertara.joya.core.kernel.executor.ResultSetExtractor;
import com.sondertara.joya.core.kernel.executor.ResultType;
import com.sondertara.joya.core.kernel.executor.RowMapper;
import com.sondertara.joya.core.kernel.executor.SingleColumnRowMapper;
import com.sondertara.joya.core.kernel.ExecutionKernel;
import com.sondertara.joya.core.kernel.PageSlice;
import com.sondertara.joya.core.kernel.statement.BatchSqlStatement;
import com.sondertara.joya.core.kernel.statement.DbType;
import com.sondertara.joya.core.kernel.statement.NamedSqlCompiler;
import com.sondertara.joya.core.kernel.statement.Operation;
import com.sondertara.joya.core.kernel.statement.SqlFormatUtils;
import com.sondertara.joya.core.kernel.statement.SqlStatement;
import com.sondertara.joya.core.kernel.statement.StatementMetadata;
import com.sondertara.joya.core.query.PageResult;
import com.sondertara.joya.core.query.pagination.PageRequest;
import com.sondertara.joya.core.result.MutationResult;
import com.sondertara.joya.utils.Strings;
import org.jspecify.annotations.Nullable;

import java.beans.IntrospectionException;
import java.beans.Introspector;
import java.beans.PropertyDescriptor;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.RecordComponent;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Stream;

/**
 * 原生参数化 SQL 链式操作门面 —— 由 {@link DataOps#sql(String, Object...)} 创建。
 *
 * <p>统一承载原生 SQL 的读（{@code list/one/first/value/page/stream/extract}）与写（{@code update/insert/batch}）收尾动作，
 * 所有执行均经过 {@link ExecutionKernel} 及其准备/观测管线（原生 SQL 不解析 AST，不经过 {@code SqlRewriter}）。
 * 默认方言注入统一由内核准备管线完成，本门面仅承载显式 {@link #dbType(DbType)} 覆写及词法预检所需方言解析。
 */
public final class SqlOps {

    private final ExecutionKernel kernel;
    private final String sql;
    private final Object[] args;
    private final @Nullable SqlStatement presetStatement;
    private Map<String, Object> namedBindings;
    private @Nullable DbType explicitDbType;

    SqlOps(ExecutionKernel kernel, String sql, Object... args) {
        this.kernel = Objects.requireNonNull(kernel, "kernel must not be null");
        this.sql = Objects.requireNonNull(sql, "sql must not be null");
        this.args = args == null ? new Object[0] : args.clone();
        this.presetStatement = null;
    }

    SqlOps(ExecutionKernel kernel, SqlStatement statement) {
        this.kernel = Objects.requireNonNull(kernel, "kernel must not be null");
        this.presetStatement = Objects.requireNonNull(statement, "statement must not be null");
        this.sql = statement.sql();
        this.args = statement.args().toArray();
    }

    /** 显式指定当前原生 SQL 的目标数据库方言类型（可选）。 */
    public SqlOps dbType(DbType dbType) {
        this.explicitDbType = dbType;
        return this;
    }

    /**
     * 绑定单个命名参数（对应 SQL 中的 {@code :name} 占位符；集合值自动展开为 {@code ?, ?, ...}）。
     *
     * <p>不可与构造器传入的位置参数 {@code args}、预构建 {@link SqlStatement} 或 {@code batch(...)} 混用。
     */
    public SqlOps bind(String name, @Nullable Object value) {
        if (Strings.isBlank(name) || name.startsWith(":")) {
            throw new IllegalArgumentException(
                    "Named SQL parameter name must not be blank or start with ':': " + name);
        }
        ensureNamedBindingAllowed();
        namedBindings.put(name, value);
        return this;
    }

    /**
     * 从 {@link Map} 批量绑定命名参数（允许传入比 SQL 占位符更多的键，后绑定同名键覆盖前者）。
     */
    public SqlOps bindMap(@Nullable Map<String, ?> params) {
        ensureNamedBindingAllowed();
        if (params != null && !params.isEmpty()) {
            for (Map.Entry<String, ?> entry : params.entrySet()) {
                String key = entry.getKey();
                if (Strings.isBlank(key) || key.startsWith(":")) {
                    throw new IllegalArgumentException(
                            "Named SQL parameter name in map must not be blank or start with ':': " + key);
                }
                namedBindings.put(key, entry.getValue());
            }
        }
        return this;
    }

    /**
     * 从 JavaBean、Java {@code record} 或普通 DTO 对象提取属性并绑定为命名参数（Map 请改用 {@link #bindMap}）。
     */
    public SqlOps bindBean(Object bean) {
        Objects.requireNonNull(bean, "bean must not be null");
        if (bean instanceof Map<?, ?>) {
            throw new IllegalArgumentException("Use bindMap(Map) for Map values instead of bindBean(Object)");
        }
        Class<?> type = bean.getClass();
        if (bean instanceof Iterable<?> || type.isArray() || ResultType.classify(type) == ResultType.SCALAR) {
            throw new IllegalArgumentException(
                    "bindBean(Object) requires a JavaBean or record instance, not scalar/collection/array: "
                            + type.getName());
        }
        ensureNamedBindingAllowed();
        extractBeanProperties(bean, namedBindings);
        return this;
    }

    private void ensureNamedBindingAllowed() {
        if (presetStatement != null) {
            throw new IllegalStateException("Cannot bind named parameters on a pre-built SqlStatement");
        }
        if (args.length > 0) {
            throw new IllegalStateException(
                    "Cannot combine positional arguments with named parameter bindings (.bind/.bindMap/.bindBean)");
        }
        if (namedBindings == null) {
            namedBindings = new LinkedHashMap<>();
        }
    }

    private SqlStatement selectStmt() {
        if (presetStatement != null) {
            return applyExplicitDbType(presetStatement);
        }
        if (namedBindings != null) {
            return NamedSqlCompiler.compile(sql, namedBindings, Operation.SELECT, resolveLexicalDbType(),
                    kernel.settings().maxInClauseSize());
        }
        return applyExplicitDbType(SqlStatement.select(sql, args));
    }

    private SqlStatement applyExplicitDbType(SqlStatement statement) {
        if (explicitDbType == null || statement.metadata().dbType() == explicitDbType) {
            return statement;
        }
        return statement.withDbType(explicitDbType);
    }

    /**
     * 仅在内核准备之前即需方言词法规则的场景（具名参数编译、分页尾句校验、DML 操作类型推断）解析方言；
     * 始终委托 {@link ExecutionKernel#dialect()}，不在门面层自行缓存以兼容动态路由方言策略。
     */
    private DbType resolveLexicalDbType() {
        if (explicitDbType != null) {
            return explicitDbType;
        }
        if (presetStatement != null && presetStatement.metadata().dbType() != null) {
            return presetStatement.metadata().dbType();
        }
        return kernel.dialect().dbType();
    }

    /**
     * 分页/截断类操作会在 SQL 末尾追加方言 LIMIT；若调用方 SQL 已自带 LIMIT，追加后会得到
     * {@code ... LIMIT 2 LIMIT ?} 这类非法 SQL。这里在发往数据库前给出明确错误。
     */
    private void rejectTrailingLimit(String operation) {
        if (SqlFormatUtils.hasTopLevelPagination(sql, resolveLexicalDbType())) {
            throw new IllegalStateException("Cannot apply " + operation
                    + "(): the SQL already contains a pagination clause (LIMIT/OFFSET/FETCH); remove it or use list()/one(): " + sql);
        }
    }

    // ===== 读收尾 =====

    /** 查询多行并映射为指定类型列表。 */
    public <T> List<T> list(Class<T> type) {
        return list(mapperForType(type));
    }

    /** 查询多行并使用自定义 {@link RowMapper} 映射。 */
    public <T> List<T> list(RowMapper<T> rowMapper) {
        return kernel.queryList(selectStmt(), rowMapper);
    }

    /** 查询多行并映射为列名到列值的有序 Map 列表。 */
    @SuppressWarnings({"unchecked", "rawtypes"})
    public List<Map<String, Object>> listMap() {
        RowMapper<Map<String, Object>> mapper = (RowMapper) kernel.mapperFor(ResultType.MAP, Map.class);
        return list(mapper);
    }

    /**
     * 严格单行查询：0 行返回 {@link Optional#empty()}，1 行返回结果，多于 1 行抛 {@link IllegalStateException}。
     */
    public <T> Optional<T> one(Class<T> type) {
        return one(mapperForType(type));
    }

    /**
     * 严格单行查询（自定义 RowMapper）：0 行返回 {@link Optional#empty()}，多于 1 行抛 {@link IllegalStateException}。
     */
    public <T> Optional<T> one(RowMapper<T> rowMapper) {
        return Optional.ofNullable(kernel.queryOne(selectStmt(), rowMapper));
    }

    /**
     * 取首行（自动附加 {@code LIMIT 1} 语义）：0 行返回 {@link Optional#empty()}，多行只取第一行。
     */
    public <T> Optional<T> first(Class<T> type) {
        return first(mapperForType(type));
    }

    /**
     * 取首行（自定义 RowMapper，自动附加 {@code LIMIT 1} 语义）。
     */
    public <T> Optional<T> first(RowMapper<T> rowMapper) {
        rejectTrailingLimit("first");
        List<T> top = kernel.queryLimit(selectStmt(), rowMapper, 0, 1);
        return top.isEmpty() ? Optional.empty() : Optional.ofNullable(top.get(0));
    }

    /**
     * 查询单列标量值（如 {@code SELECT count(*)} / {@code SELECT max(age)}）。
     */
    public <T> Optional<T> value(Class<T> scalarType) {
        return one(new SingleColumnRowMapper<>(scalarType));
    }

    /**
     * 执行计数 SQL 并返回 {@code long}（无结果时返回 0L）。
     */
    public long count() {
        return value(Long.class).orElse(0L);
    }

    /** 分页查询。 */
    public <T> PageResult<T> page(Class<T> type, PageRequest pageRequest) {
        return page(mapperForType(type), pageRequest);
    }

    /** 分页查询（自定义 RowMapper）。 */
    public <T> PageResult<T> page(RowMapper<T> rowMapper, PageRequest pageRequest) {
        Objects.requireNonNull(pageRequest, "pageRequest must not be null");
        rejectTrailingLimit("page");
        if (!pageRequest.needTotal()) {
            int size = pageRequest.size();
            List<T> fetched = kernel.queryLimit(
                    selectStmt(), rowMapper, pageRequest.offset(), (long) size + 1L);
            boolean hasNext = fetched.size() > size;
            List<T> rows = hasNext ? new ArrayList<>(fetched.subList(0, size)) : fetched;
            return PageResult.of(rows, -1L, pageRequest.page(), size, hasNext);
        }
        PageSlice<T> slice = kernel.queryPage(
                selectStmt(), rowMapper, pageRequest.offset(), pageRequest.size());
        return PageResult.of(slice.rows(), slice.total(), pageRequest.page(), pageRequest.size());
    }

    /** 按方言偏移量与行数截取结果列表。 */
    public <T> List<T> limit(Class<T> type, long offset, long limit) {
        rejectTrailingLimit("limit");
        return kernel.queryLimit(selectStmt(), mapperForType(type), offset, limit);
    }

    /**
     * 流式查询（调用方必须使用 {@code try-with-resources} 关闭返回的 {@link Stream}）。
     */
    public <T> Stream<T> stream(Class<T> type) {
        return stream(mapperForType(type));
    }

    /**
     * 流式查询（自定义 RowMapper，调用方必须使用 {@code try-with-resources} 关闭返回的 {@link Stream}）。
     */
    public <T> Stream<T> stream(RowMapper<T> rowMapper) {
        return kernel.queryStream(selectStmt(), rowMapper);
    }

    /** 使用底层 {@link ResultSetExtractor} 提取自定义结果。 */
    public <T> T extract(ResultSetExtractor<T> extractor) {
        return kernel.query(selectStmt(), extractor);
    }

    // ===== 写收尾 =====

    /** 执行 UPDATE / DELETE / DDL 语句，返回受影响行数。 */
    public int update() {
        SqlStatement stmt = presetStatement != null
                ? applyExplicitDbType(presetStatement)
                : dmlStmt(sql, args);
        return kernel.update(stmt);
    }

    /** 执行 INSERT 语句，返回包含生成键与真实影响行数的 {@link MutationResult}。 */
    public MutationResult insert() {
        SqlStatement stmt;
        if (presetStatement != null) {
            stmt = applyExplicitDbType(presetStatement);
        } else if (namedBindings != null) {
            stmt = NamedSqlCompiler.compile(sql, namedBindings, Operation.INSERT, resolveLexicalDbType(),
                    kernel.settings().maxInClauseSize());
        } else {
            stmt = applyExplicitDbType(SqlStatement.insert(sql, args));
        }
        var slice = kernel.insertExecute(stmt);
        return MutationResult.ofInsert(slice.affectedRows(), slice.generatedKey());
    }

    /** 使用当前 SQL 模板执行批量参数更新。 */
    public int[] batch(List<Object[]> batchArgs) {
        return batch(batchArgs, kernel.settings().batchSize());
    }

    /** 使用当前 SQL 模板并按指定分片大小执行批量参数更新。 */
    public int[] batch(List<Object[]> batchArgs, int batchSize) {
        return batchResult(batchArgs, batchSize).batchCounts();
    }

    /**
     * 使用当前 SQL 模板执行批量参数更新，返回折算受影响行数（处理 {@code SUCCESS_NO_INFO = -2}）与生成键的 {@link MutationResult}。
     */
    public MutationResult batchResult(List<Object[]> batchArgs) {
        return batchResult(batchArgs, kernel.settings().batchSize());
    }

    /**
     * 使用当前 SQL 模板并按指定分片大小执行批量参数更新，返回折算受影响行数的 {@link MutationResult}。
     */
    public MutationResult batchResult(List<Object[]> batchArgs, int batchSize) {
        ensureBatchBindingsAllowed();
        if (batchArgs == null || batchArgs.isEmpty()) {
            if (presetStatement != null && !presetStatement.parameters().isEmpty()) {
                throw new IllegalArgumentException("batch template must not carry parameters; pass them as rows");
            }
            return MutationResult.EMPTY;
        }
        SqlStatement batchTemplate;
        if (presetStatement != null) {
            batchTemplate = applyExplicitDbType(presetStatement);
        } else {
            DbType dbType = resolveLexicalDbType();
            batchTemplate = SqlStatement.of(sql, List.of(),
                    StatementMetadata.builder(SqlFormatUtils.inferDmlOperation(sql, dbType))
                            .dbType(dbType)
                            .build());
        }
        var slice = kernel.batchExecute(BatchSqlStatement.fromTemplate(batchTemplate, batchArgs, batchSize));
        return MutationResult.ofBatch(slice.batchCounts(), slice.generatedKeys());
    }

    private void ensureBatchBindingsAllowed() {
        if (namedBindings != null) {
            throw new IllegalStateException(
                    "Named parameter bindings (.bind/.bindMap/.bindBean) are not supported with positional batch()");
        }
        if (presetStatement == null && args.length > 0) {
            throw new IllegalStateException(
                    "Positional arguments passed to sql(sql, args...) cannot be combined with batch(); "
                            + "pass all parameters via batch rows");
        }
    }

    private SqlStatement dmlStmt(String sql, Object[] args) {
        DbType dbType = resolveLexicalDbType();
        Operation op = SqlFormatUtils.inferDmlOperation(sql, dbType);
        if (namedBindings != null) {
            return NamedSqlCompiler.compile(sql, namedBindings, op, dbType,
                    kernel.settings().maxInClauseSize());
        }
        SqlStatement stmt = switch (op) {
            case INSERT -> SqlStatement.insert(sql, args);
            case DELETE -> SqlStatement.delete(sql, args);
            case SELECT -> SqlStatement.select(sql, args);
            case TRUNCATE, DDL -> SqlStatement.of(sql, op, args);
            default -> SqlStatement.update(sql, args);
        };
        return dbType != null ? stmt.withDbType(dbType) : stmt;
    }

    /**
     * 对业务集合直接执行批量 SQL（使用映射函数提取每行参数数组）。
     *
     * @param items         业务对象集合
     * @param argsExtractor 将单个业务对象转换为参数数组的函数
     */
    public <T> int[] batch(Collection<T> items, Function<T, Object[]> argsExtractor) {
        return batch(items, kernel.settings().batchSize(), argsExtractor);
    }

    /**
     * 对业务集合按指定分片大小执行批量 SQL。
     */
    public <T> int[] batch(Collection<T> items, int batchSize, Function<T, Object[]> argsExtractor) {
        return batchResult(items, batchSize, argsExtractor).batchCounts();
    }

    /**
     * 对业务集合直接执行批量 SQL，返回折算受影响行数的 {@link MutationResult}。
     */
    public <T> MutationResult batchResult(Collection<T> items, Function<T, Object[]> argsExtractor) {
        return batchResult(items, kernel.settings().batchSize(), argsExtractor);
    }

    /**
     * 对业务集合按指定分片大小执行批量 SQL，返回折算受影响行数的 {@link MutationResult}。
     */
    public <T> MutationResult batchResult(Collection<T> items, int batchSize, Function<T, Object[]> argsExtractor) {
        Objects.requireNonNull(argsExtractor, "argsExtractor must not be null");
        if (items == null || items.isEmpty()) {
            return batchResult(List.of(), batchSize);
        }
        List<Object[]> rows = new ArrayList<>(items.size());
        for (T item : items) {
            rows.add(argsExtractor.apply(item));
        }
        return batchResult(rows, batchSize);
    }

    private <T> RowMapper<T> mapperForType(Class<T> type) {
        Objects.requireNonNull(type, "result type must not be null");
        return kernel.mapperFor(ResultType.classify(type), type);
    }

    private static final MethodType BEAN_READER_TYPE = MethodType.methodType(Object.class, Object.class);

    private record BeanPropertyReader(String name, MethodHandle handle) {
        @Nullable
        Object read(Object bean) throws Throwable {
            return (Object) handle.invokeExact(bean);
        }
    }

    private static final ClassValue<List<BeanPropertyReader>> BEAN_READERS = new ClassValue<>() {
        @Override
        protected List<BeanPropertyReader> computeValue(Class<?> type) {
            MethodHandles.Lookup lookup = MethodHandles.lookup();
            Map<String, BeanPropertyReader> readers = new LinkedHashMap<>();
            try {
                if (type.isRecord()) {
                    for (RecordComponent component : type.getRecordComponents()) {
                        Method accessor = component.getAccessor();
                        accessor.trySetAccessible();
                        MethodHandle mh = lookup.unreflect(accessor).asType(BEAN_READER_TYPE);
                        readers.put(component.getName(), new BeanPropertyReader(component.getName(), mh));
                    }
                    return List.copyOf(readers.values());
                }
                PropertyDescriptor[] descriptors = Introspector.getBeanInfo(type, Object.class).getPropertyDescriptors();
                for (PropertyDescriptor pd : descriptors) {
                    Method readMethod = pd.getReadMethod();
                    if (readMethod != null) {
                        readMethod.trySetAccessible();
                        MethodHandle mh = lookup.unreflect(readMethod).asType(BEAN_READER_TYPE);
                        readers.put(pd.getName(), new BeanPropertyReader(pd.getName(), mh));
                    }
                }
                Class<?> cursor = type;
                while (cursor != null && cursor != Object.class && !cursor.getName().startsWith("java.")) {
                    for (Field field : cursor.getDeclaredFields()) {
                        if (!Modifier.isStatic(field.getModifiers())
                                && !field.isSynthetic()
                                && !readers.containsKey(field.getName())
                                && field.trySetAccessible()) {
                            MethodHandle mh = lookup.unreflectGetter(field).asType(BEAN_READER_TYPE);
                            readers.put(field.getName(), new BeanPropertyReader(field.getName(), mh));
                        }
                    }
                    cursor = cursor.getSuperclass();
                }
                return List.copyOf(readers.values());
            } catch (ReflectiveOperationException | IntrospectionException e) {
                throw new IllegalArgumentException(
                        "Failed to introspect properties for bindBean() on " + type.getName(), e);
            }
        }
    };

    private static void extractBeanProperties(Object bean, Map<String, Object> target) {
        Class<?> type = bean.getClass();
        List<BeanPropertyReader> readers = BEAN_READERS.get(type);
        try {
            for (BeanPropertyReader reader : readers) {
                target.put(reader.name(), reader.read(bean));
            }
        } catch (RuntimeException | Error e) {
            throw e;
        } catch (Throwable e) {
            throw new IllegalArgumentException(
                    "Failed to extract properties for bindBean() from " + type.getName(), e);
        }
    }
}
