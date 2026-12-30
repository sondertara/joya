# Changelog

本文件记录 Joya 各版本的架构契约、安全修复与重要行为变更。

## [Unreleased]

## [1.3.0] - 2026-12-30

### Added（新增能力）
- **正式支持 Spring Boot 4.x 与跨代共享支撑层拆分（`joya-spring-boot-support` + `joya-spring-boot-starter` [Boot 4] + `joya-spring-boot3-starter` [Boot 3]）**：
  - 抽取跨代共享模块 `joya-spring-boot-support`（承载 `SpringTxEngine`、`SpringConnectionProvider`、`SpringSqlExceptionTranslator`、`JoyaClientRegistry`、`JoyaClientAssembler`、`JoyaProperties`、`@JoyaMapperScan`、`JoyaObservationExecutionListener` 与共用条件/注册器，内部协作类均标注 `@Internal`，经 `ArchitectureGuardTest` 强制零 Boot 3/4 移包类依赖；业务项目无需直接引入）。
  - **Breaking（Starter 坐标代际切换）**：`joya-spring-boot-starter` 升级对齐 **Spring Boot 4.x**（适配 Boot 4 模块化包路径与 `@JoyaTest` `optional:` 切片导入；Boot 4 使用 `@JoyaTest` 需在 `test` scope 引入 `spring-boot-starter-jdbc-test`）；新增 `joya-spring-boot3-starter` 承接 **Spring Boot 3.x** 用户。两套 Starter 互斥不可同时引入，原 `1.2.x` Boot 3 用户升级 `1.3.0` 时请将坐标切换为 `joya-spring-boot3-starter`。
- **可配置的 `IN` 子句上限与分片步长（`maxInClauseSize`，`joya-core` + Spring Starters）**：
  - `JoyaSettings` 新增 `maxInClauseSize`（默认 `1000`，必须大于 `0`），作为全链路唯一真相源贯穿 `SqlRenderer`（`IN` / `NOT IN` 上限校验与 `chunked` 德摩根分片）、`NamedSqlCompiler`（具名集合展开上限）、`EntityFinder`、`EntityOps` 与 `UpsertPlanner`。
  - `JoyaClient.Builder` 新增 `maxInClauseSize(int)`；Spring Boot Starter 新增 `joya.max-in-clause-size`、`joya.primary.max-in-clause-size` 与 `joya.datasources[i].max-in-clause-size`。
- **查询模板显式复制与统一原始 SQL 片段 `?N` 重排（`joya-core`）**：
  - 新增 `Query.copy()` 显式复制查询分支，取代内部 `fork()`，保证分支互不污染。
  - 统一 `WhereCriterion.addCondition`、`EntityUpdate.setExpr`、`Exprs.raw` 走 `SqlFormatUtils.normalizeFragment`，支持 `?1`/`?2` 乱序重排与重复引用、禁止与匿名 `?` 混用，并明确补充防 SQL 注入边界 Javadoc。

### Changed（架构演进与 Breaking Changes）
- **配置底座收敛为独立叶子包 `com.sondertara.joya.core.config`（Breaking）**：
  - 将 `JoyaSettings`、`NamingPolicy`、`TableNameResolver`、`QuoteStyle` 统一迁移至零内部依赖的 `com.sondertara.joya.core.config` 包，删除冗余的 `ExecutionOptions`、`core.naming.*`、`kernel.dialect.QuoteStyle` 与 `NamingPolicy.maxJoinTable`（收敛到 `JoyaSettings.maxJoinTable`）。
  - 迁移指引：更新 import 为 `com.sondertara.joya.core.config.{JoyaSettings, NamingPolicy, TableNameResolver, QuoteStyle}`；`JoyaSettings` 统一采用扁平访问器（如 `settings.queryTimeoutSeconds()`、`settings.batchSize()`、`settings.maxInClauseSize()`、`settings.maxJoinTable()`），且所有数值参数与 `JoyaProperties` 保持一致的 fail-fast 校验（`queryTimeoutSeconds < 0` 或 `batchSize / maxInClauseSize / maxJoinTable <= 0` 立即抛 `IllegalArgumentException`）。
- **公开 API 边界收敛、`@Internal` 守卫与 `TxEngine` SPI 解耦（Breaking）**：
  - 收紧顶层门面内部构造器与内核暴露面：`Query` 移除公开构造器、`bind(ExecutionKernel)` 与 `toAstStatement()`（改由 `@Internal` 桥接类 `Queries` 提供跨包装配）；`SqlOps`、`TxImpl` 构造器改为包内可见，移除 `EntityOps.of(ExecutionKernel, Class)`；`QueryAstBuilder` / `QueryExecutor` 转为无状态静态工具类。
  - 收窄公开 SPI `TxEngine.open` 签名为 `open(ConnectionProvider, JoyaSettings, TxOptions)`，彻底剥离对 `@Internal ExecutionKernel` 的依赖；将 `@Internal` 改为 `RetentionPolicy.RUNTIME`，并在 `ArchitectureGuardTest` 新增全仓守卫禁止非 `@Internal` 公开签名暴露 `@Internal` 类型。
- **Spring 加入外层事务与 `retryOnDeadlock` 冲突快速失败（Breaking）**：
  - 在外层已存在 Spring `@Transactional` 事务时，调用 `joya.tx().retryOnDeadlock(N)`（`N > 1`）改为立即抛 `TxException` 快速失败（提示改用 `.requiresNew().retryOnDeadlock(N)` 或在外层事务边界外重试），消除以往静默跳过重试的语义落差；`retryOnDeadlock(1)` 及 `.requiresNew().retryOnDeadlock(N)` 正常放行。
- **配置模型与文档连接池去 Hikari 化（`joya-spring-boot-starter`）**：
  - 将 `JoyaProperties` 自建数据源扩展属性 `joya.primary.hikari` / `joya.datasources[i].hikari` 更名为连接池中立的 `pool-properties`（`poolProperties`），同步更新 `DataSourceSpecResolver`、`JoyaDataSourceFactory` 校验报错与单元测试（覆盖非 Hikari 风格属性绑定验证）。
  - 澄清 `README.md`、`README.zh-CN.md`、`docs/quick_start.md` 与 `AGENTS.md` 中的连接池无关契约：Joya 核心与 Starter 均不绑定特定连接池，仅遵循 Spring Boot ORM Starter 惯例传递引入 `spring-boot-starter-jdbc`（默认自带 HikariCP 开箱即用），支持排除替换或通过 `type` / `pool-properties` / `data-source-bean` 接入 Druid、DBCP2、Tomcat JDBC 等任意连接池，并在检测到 HikariCP 时可选桥接 Micrometer 指标。

### Fixed（缺陷修复与契约加固）
- **修复 `SqlOps.batchResult` 静默忽略构造期位置参数与空批绕过校验**：`ensureBatchBindingsAllowed()` 统一在空批与非空批入口拒绝构造期位置参数、命名绑定及预设语句带参。
- **修复编号占位符 `?N` 静默丢弃多余实参**：`SqlFormatUtils.normalizeFragment` 与 `StatementPreparer.normalizeNumberedParameters` 均校验所有传入参数至少被引用一次，防止删减 SQL 条件时遗留多余实参被静默忽略。
- **移除 Lombok 依赖并升级 JaCoCo 至 `0.8.14`（JDK 25 构建就绪）**：彻底移除全仓残留的 `org.projectlombok:lombok` 编译依赖（改用标准 Java getter 与 SLF4J `LoggerFactory`），将 `jacoco-maven-plugin` 升级至支持 Java 25 的 `0.8.14`。
- **加固 `JdbcExecutor.guardConnection` 代理契约与文档同步**：代理连接显式拦截 `Connection.abort(Executor)` 抛 `UnsupportedOperationException`；同步修正 `DataOps.script` / `JoyaClient.script` 在 Spring `@Transactional` 下的连接归属说明及 `Tx.withSettings` 返回受限 `DataOps` 视图的契约说明。

## [1.2.1] - 2026-12-03

### Added（新增能力）
- **数据库初始化时序保证与单库健康检查开关（`joya-spring-boot-starter`）**：
  - `JoyaAutoConfiguration` 补充 `SqlInitializationAutoConfiguration` 排序并导入 `DatabaseInitializationDependencyConfigurer`，新增 `JoyaDependsOnDatabaseInitializationDetector`（注册于 `META-INF/spring.factories`），确保包括自定义 `@Bean JoyaClient` 在内的所有客户端均在 Flyway / Liquibase / `schema.sql` 建表完成之后初始化。
  - `joya.primary` / `joya.datasources[i]` 新增 `health-check` 配置开关（默认 `true`），支持将非核心归档/报表旁路库从 `joyaHealthContributor` 中排除而不影响其 Micrometer Hikari 指标采集。
  - 新增 `joya.primary.strict-transaction-binding`（默认 `true`）：当 `use-spring=true` 或主库配置 `data-source-bean` 且容器存在未匹配主 `DataSource` 的关系型事务管理器（`DataSourceTransactionManager` / `JpaTransactionManager` / 绑定 `DataSource` 的 `ResourceTransactionManager`）时默认 Fail-Fast 阻断启动（不误杀异构非关系型事务管理器，显式设为 `false` 可降级纯 JDBC 引擎）。

### Changed（架构演进）
- **`RowCursor` Pull 游标与单层流式观测重构（`joya-core`）**：
  - `Executor` 端口流式查询由 Push 态 `queryStream` 升级为 Pull 态 `openCursor`（新增 `RowCursor` 与 `ResultSetCursor`，移除 `ResultSetSpliterator`）；`ExecutionObserver.observeStream` 在游标之上构建唯一一层 `Stream` 与单一 `closeRegistrar` 关闭钩子，覆写 `forEachRemaining` 消除每行 Lambda 分配，物理隔离游标/映射异常（`onError`）与下游业务异常，并以单调终态控制防止逃逸流关闭后倒置触发 `onError`。
- **`DataSourceSpec` 密封装配模型与 `@JoyaMapperScan` 原生声明式依赖图（`joya-spring-boot-starter`）**：
  - 引入 `sealed interface DataSourceSpec`（`SpringPrimary` / `BeanRef` / `SelfManaged`）与单一 `DataSourceSpecResolver` 归类校验入口，统一 `JoyaAutoConfiguration`、`JoyaNamedClientsAutoConfiguration`、`JoyaClientAssembler` 的分支逻辑与主库 `BeanRef` 严格事务语义，彻底消除配置条件分裂。
  - `@JoyaMapperScan` 扫描注册器实现 `Ordered`（排在 `NamedClientRegistrar` 之后），命中目标 `JoyaClient` Bean 时直接使用 Spring 原生声明式 `factoryBeanName + factoryMethodName("mapper")` 注册，由容器原生接管初始化依赖与优雅停机逆序销毁（边缘动态场景回退精简后的 `JoyaMapperFactoryBean`）。

### Fixed（缺陷修复与生产加固）
- **事务管理器定制、条件收窄与测试切片补齐（`joya-spring-boot-starter`）**：
  - 自管 `JoyaManagedTransactionManager` 装配时自动应用 `TransactionManagerCustomizers`（同步于 `@JoyaTest` 补入 `TransactionManagerCustomizationAutoConfiguration`），使 `spring.transaction.*` 全局配置生效；主 `transactionManager` 退让条件收窄为 `PlatformTransactionManager.class`，避免非平台型 `TransactionManager`（如响应式管理器）误伤主 JDBC 事务管理器。
- **位置参数 SQL 日志兜底脱敏（`joya-spring-boot-starter`）**：
  - 默认 `joya.sql-log-redact-patterns` 补充 `api[_-]?key`、`access[_-]?key`、`private[_-]?key`，并在 `JoyaSqlLogSupport` 中对含敏感标识符词元（含多行 SQL 及引号内连字符列名）的原生 `?` 位置参数做整句位置参数兜底掩码，同时保留 `:name` 具名参数精确脱敏。

## [1.2.0] - 2026-11-24

### Added（新增能力）
- **AST 2.0 单趟流式编译器与离线查询复用（`joya-core`）**：
  - 统一 `SqlNode` 强类型 AST 与密封 `SqlNode.Param.Binding`（`Bound` / `RowSlot`），补齐二元表达式结合律自动加括号与 `SqlNode.Insert.rows` 深冻结；`SqlRenderer` 在单 `StringBuilder` 内单趟完成物理 SQL、参数与 `BatchSlot` 编译，彻底消除两趟渲染与正则二次改写。
  - 新增 `DataOps.from(Query<T>)` 支持将离线构造的 `Query.of(...)` 绑定至任意 `JoyaClient` 或 `Tx` 执行。
- **标准 JPA `@Convert` 双向列转换与 JSR-310 `Instant` 一等支持（`joya-core`）**：
  - 新增 `ColumnConverter` 封装标准 JPA `AttributeConverter<X, Y>`（同时兼容 `jakarta.persistence` 与 `javax.persistence`，经 `ClassValue` 与预绑定 `MethodHandle.invokeExact` 实现热路径零反射开销；支持 Field 与 Getter/Record 访问器单源一致解析）。
  - 全链路贯通实体写入/批量/Upsert、`WhereCriterion` 条件、实体/Record 读取、单列与位置投影、`MAX`/`MIN` 聚合回转，以及普通 DTO/Record 自动透传源实体列转换器（含非标量字段如 `List<String>`）；同步内置 `java.time.Instant` JDBC 双向读写兼容。
- **`@Version` 乐观锁全生命周期与 `batchExecuteExact` 精确批执行（`joya-core`）**：
  - 新增 `VersionMetadata`（支持 `short/Short`、`int/Integer`、`long/Long`）与 `OptimisticLockException`；`insert` / `insertAll` / `EntityInsert` 自动初始化 `null` 版本为 `0` 并回写实体。
  - 单条与批量更新/删除（`update`/`patch`/`updateAll`/`patchAll`/`delete(entity)`/`deleteAll(entities)`）统一注入 `WHERE pk = ? AND version = ?`，批量路径走新增的 `Executor.batchExecuteExact`（单连接复用单条 `PreparedStatement` 逐行 `executeUpdate()`），彻底杜绝 JDBC `SUCCESS_NO_INFO (-2)` 造成的静默并发冲突漏判，并采用跨分组/跨分片**两阶段内存版本号回写**（全部数据库行确认成功后统一推进内存版本）。
  - `save` / `saveAll` 对 `@Version` 实体自动禁用原生 UPSERT 改为先查后写；`deleteById` / `deleteByIds` 保持按主键强制删除语义。
- **Spring Boot 3 主 ORM 级集成、`@JoyaTest` 与 Micrometer Observation（`joya-spring-boot-starter`）**：
  - Starter 升级为主 ORM 与旁路多数据源一体：`JoyaAutoConfiguration` 严格排在 `DataSource`、`DataSourceTransactionManager`、`HibernateJpa`、`Jta`、`Flyway`、`Liquibase` 之后、`TransactionAutoConfiguration` 之前。
  - 支持自管数据源事务桥接（`JoyaManagedTransactionManager` 强类型识别，零循环依赖）：自建主库（`joya.primary.use-spring=false`）在无外部 `TransactionManager` 时自动暴露 `@Primary transactionManager` 并触发 `@EnableTransactionManagement`；扩展库支持 `expose-transaction-manager=true` 暴露非 `@Primary` `<name>TransactionManager`（自动提升容器唯一默认 TM 为 `@Primary` 保护无限定 `@Transactional`，并在无主 TM 时自动兜底激活事务代理）。
  - 自建 `HikariDataSource` 建池即确立默认 `joya-<name>` 池名，存在 `MeterRegistry` 时由 `JoyaActuatorAutoConfiguration` 自动绑定 `MicrometerMetricsTrackerFactory`。
  - 新增 `JoyaObservationAutoConfiguration` 与 `JoyaObservationExecutionListener`（基于 Micrometer `ObservationRegistry`，零 `ThreadLocal` 泄漏，覆盖流式查询 `onStreamClosed` 生命周期并以 `WeakReference + ReferenceQueue` 防止遗弃流内存泄漏；支持 `joya.observation.enabled` 与 `joya.observation.include-sql`）。
  - 新增数据访问层切片测试注解 `@JoyaTest`（对标 `@JdbcTest`，自动过滤 `@Service`/`@Controller`，默认 `@Transactional` 回滚并支持 `properties` 覆写与 `@JoyaMapperScan`）。

### Changed（行为与契约变更）
- **废弃自定义转换注解与历史内部中间层（Breaking）**：
  - **Breaking**：移除 `@FieldAlias` 与 `TypedConverter`；迁移指引：列别名请改用标准 `@Column(name = ...)`，列值双向转换请改用标准 JPA `@Convert(converter = ...)` + `AttributeConverter<X, Y>`。
  - **Breaking**：移除 `TaraException`；迁移指引：请统一捕获 `DbException`（乐观锁冲突请捕获子类 `OptimisticLockException`）。
  - **Breaking**：移除旧两趟渲染与内部工厂类（`RenderContext`、`QueryRenderer`、`ColumnAlias`、`EntitySnapshot`、`EntityWriter`、`core.statement.factory.*`），统一收敛于 `TableScope` + `EntityStatements` + `SqlRenderer`。
- **Starter 开箱即用依赖升级**：
  - `joya-spring-boot-starter` 默认传递引入 `spring-boot-starter-jdbc`（HikariCP + JDBC + Tx）与非可选 `jakarta.persistence-api`，纯 Joya Spring Boot 3 项目仅需引入 Starter 与数据库驱动即可开箱即用。

### Fixed（缺陷修复与契约打磨）
- **事务启动器与重试配置护栏收敛（`joya-core`）**：
  - `TxOptions` 校验 `retryAttempts >= 0`，`TxStarter#retryOnDeadlock(int)` 校验总尝试次数 `maxAttempts >= 1`（传入 `<= 0` 快速抛 `IllegalArgumentException`），`TxStarter#begin()` 在已配置 `retryOnDeadlock(> 1)` 时立即抛出 `IllegalStateException` 拒绝静默失效。
  - `TxStarter#call` 捕获异常清理时先判 `!tx.isCompleted()` 再调用 `tx.rollback()`，避免手动提前 `commit()` / `rollback()` 或 I7 触发后在主异常上附带多余 `IllegalTxStateException` suppressed；仅在实际触发可重试死锁却因 `!isPhysicalRollbackConfirmed()`（如加入外层 Spring 事务未配 `requiresNew()`）跳过重试时输出 `WARN` 诊断日志。
  - 修正 `Tx#setRollbackOnly()` 与 `TxStarter#retryOnDeadlock(int)` Javadoc 契约说明。
- **执行内核资源安全与映射热路径加固**：
  - 通过 `ConnectionProvider.onStreamClose` 将流式查询资源释放与事务托管生命周期正交化；加固 `DialectStrategy` 单飞探测缓存、单连接异常翻译与 `BeanRowMapper` 预适配 `MethodHandle.invokeExact` 安全发布。

## [1.1.1] - 2026-11-19

### Changed（行为与契约变更）
- **查询逻辑运算符语义重构（Breaking）**：
  - **Breaking**：将 `com.sondertara.joya.core.query.LinkType` 重命名为 `LogicalOperator`（`AND` / `OR`），移除原带前后空格的 `toString()`；`WhereCriterion` 移除 Lombok `@Getter` 依赖并将内部字段 `currentOpt` 规范为 `operator`（同步提供 `getOperator()`）。
- **分页动态筛选嵌套组重构为递归 `FilterGroup`（Breaking）**：
  - **Breaking**：移除 `PageQueryRequest.Nested` 内部类及 `nested` 单槽位字段，改为顶层可递归组合的 `FilterGroup` 与 `PageQueryRequest.filterGroups` 列表（支持任意 `AND` / `OR` 并列与多层递归嵌套，内置 `FilterGroup.MAX_DEPTH = 8` 深度保护与 `copy()` / `clone()` 深拷贝校验）。
  - 迁移指引：`PageQueryRequest.Nested` 请替换为 `FilterGroup` 及 `PageQueryRequest#addOrGroup` / `#addAndGroup` / `#addFilterGroup`；`LinkType` 请替换为 `LogicalOperator`。

### Fixed（缺陷修复）
- **修复 `rootOperator = OR` 下嵌套组外层隔离不足的问题**：
  - `PageQueryParams.of(PageQueryRequest)` 在 `rootOperator == LogicalOperator.OR` 时将顶层 `filters` 与所有 `filterGroups` 一并包裹进同一 `orNested(...)` 括号组，防止多组或组合条件在衔接外层 `.where(...)`（如租户隔离）时因优先级泄漏；并在入口及构建期强制校验 `FilterGroup.MAX_DEPTH`。

## [1.1.0] - 2026-11-19

### Added（新增能力）
- **按需 `@JoyaMapperScan` 扫描注入与主库 `@Qualifier` 对称性（`joya-spring-boot-starter`）**：
  - 新增 `@JoyaMapperScan` 与 `@JoyaMapperScans`（支持 `@Repeatable` 分包配置多数据源）：默认仍保持免扫描零开销，显式标注后由基础设施级 `BeanDefinitionRegistryPostProcessor` 扫描具化了实体类型参数的独立 `JoyaMapper` 子接口（自动忽略未具化的泛型中间父接口，并对用户手工声明的同名 `@Bean` 自动退让）。
  - 支持三级数据源路由优先级：**Mapper 接口 `@Qualifier("dsName")` > `@JoyaMapperScan(client = "dsName")` > 主库 `JoyaClient`**；通过 `FactoryBean.OBJECT_TYPE_ATTRIBUTE` 注册，类型匹配期零提前实例化且原生兼容 Spring Boot 3 AOT。
  - `JoyaNamedClientsAutoConfiguration` 为默认主库 `joyaClient` 同步补齐 `@Qualifier(primaryName)`（默认 `"primary"` 或 `joya.primary.name`，保留 `@Primary`），使 `@Autowired JoyaClient` 与 `@Qualifier("primary") JoyaClient` 完全对称。
- **批量语句交错槽位绑定模型（`BatchSlot`）**：
  - `BatchSqlStatement` 引入 `BatchSlot`（`Row` / `Const` / `RowRef`）与 `SqlRenderer.RenderedBatch`，允许 `SqlRewriter` 在批量 `INSERT` / `UPDATE` / `UPSERT` AST 的任意位置（前置、中间交错或尾部）插入常量参数或重写列槽位，彻底解除旧“行参数 + 尾部追加参数”固定布局假设，并在 `StatementPreparer` 强制执行占位符与槽位数守卫及 `preservesConjunctPredicate` 合取谓词守卫。
- **顶层构建器与流式门面快捷能力补齐**：
  - `JoyaClient.Builder` 新增 `queryTimeout(Duration)`、`batchSize(int)`、`tableNameResolver(TableNameResolver)`、`quoteStyle(QuoteStyle)` 快捷入口；`JoyaSettings` 与 `JoyaSettings.Builder` 新增 `withQueryTimeout(Duration)` / `queryTimeout(Duration)`（亚秒正值向上取整至 1 秒）。
  - `EntityInsert` 新增 `valueIfPresent(IGetter, V)` 与 `valueIfPresent(String, Object)`；`EntityUpdate` 新增 `setIfPresent(String, Object)`（传入 `null` 值时同样立即执行列名与可写性校验）；`DataOps` 新增 `script(String)`。

### Fixed（缺陷修复）
- **`EntityOps.deleteAll` 主键值原样绑定与超长分片前置空值校验**：
  - 修复 `EntityOps.deleteAll` 对非 `Serializable` 标量主键值调用 `.toString()` 导致与单条 `delete(T)` 参数类型不一致的问题，并在超过 1000 条触发分片删除前统一完成 `null` 元素及 `null` 主键前置校验，消除跨分片半程失败的部分提交风险。
- **参数来源分类精确化与超大行数翻页判定修正**：
  - `QueryRenderer` 将 `HAVING` 子句参数来源修正为 `ParameterSource.HAVING`，各数据库方言分页参数统一标记为 `ParameterSource.PAGINATION`。
  - `PageResult.hasNext()` 在已知总数模式下改为 64 位无截断计算 `((long) page + 1L) * (long) size < total`，修复 `totalPages > Integer.MAX_VALUE` 时的截断误判；`PageQueryRequest` 补齐 `toString()`。
- **内核观测作用域与内部重复逻辑收敛**：
  - `ExecutionObserver` 收窄 `try` 作用域避免误捕获监听器自身 `afterExecute` 异常；收敛 `EntityMetadataContext.requirePrimaryKey` / `requireAssignedPrimaryKey`、`Ordered.sort`、`ColumnMetaProvider` 值类型解析及 `EntityDeleter` 冗余包装壳。

### Changed（行为与契约变更）
- **全链路分页模型彻底统一为 0-based `page` + `size`（Breaking）**：
  - **Breaking**：`PageRequest`、`PageQueryRequest` 与 `PageResult` 全链路统一为 **0-based** 页索引（第 1 页 `page = 0`）与 `size`（每页条数）：
    - `PageRequest`：保留唯一工厂 `PageRequest.of(int page, int size)` / `of(int page, int size, boolean needTotal)` 与 `withoutTotal()`，移除 `ofOneBased`、`ofZeroBased`、`getPageNum`、`getPageSize`；
    - `PageQueryRequest`：字段与读写器由 `pageNum = 1` / `pageSize = 20` 改为 `page = 0` / `size = 20`（`normalizedPage()` / `normalizedSize()`）；
    - `PageResult`：字段、静态工厂、`Builder` 及 JSON 序列化属性统一为 `items`、`total`、`page`（0-based）、`size`、`totalPages`、`hasPrev`（`page > 0`）、`hasNext`，移除 `pageNum`、`pageSize`、`getCurrentPage`、`getData`。
- **顶层门面方法与构造入口单一契约收敛（Breaking）**：
  - **Breaking**：`JoyaMapper` 移除隐式全表删库的无参 `deleteAll()`（清空表请显式调用 `truncate()` 或 `ops().delete().allowAll().execute()`），并将接收实体的 `updateById(T)` / `patchById(T)` 重命名为 `update(T)` / `patch(T)`（与 `EntityOps` 对齐，`*ById` 仅用于接收主键值）。
  - **Breaking**：`MutationResult` 将 `getGeneratedKey(Class)` / `getGeneratedKeys(Class)` 重命名为无前缀 `generatedKey(Class)` / `generatedKeys(Class)`，与 record 组件风格一致。
  - **Breaking**：`JoyaClient` 移除公开构造器 `new JoyaClient(DataSource)`，统一收敛于 `JoyaClient.create(DataSource)` 与 `JoyaClient.builder(DataSource)`。

## [1.0.1] - 2026-11-18

### Added（新增能力）
- **客户端身份可观测性与多库 SQL 日志标签（`JoyaClient.Builder.clientName` + `SqlExecutionContext.clientName`）**：
  - `JoyaClient.Builder` 新增 `clientName(String)`，`JoyaClient` 与 `SqlExecutionContext` 新增 `clientName()` 强类型访问器（随 `tx(...)` 显式事务与 `withSettings(...)` 派生视图自动继承）。
  - `joya-spring-boot-starter` 自动为每个客户端注入注册名（如 `primary`、`order`），内置 `joyaSqlLogListener` 输出 `[Joya SQL][<clientName>]` / `[Joya SQL SLOW][<clientName>]` / `[Joya SQL ERROR][<clientName>]`，自定义全局 `SqlExecutionListener` 同样可直接区分目标数据源。

### Fixed（缺陷修复）
- **修复多数据源 `SpringTxEngine` 物理连接/`ThreadLocal` 泄漏与交错重入回调错挂（P0-2）**：
  - `SpringTxSession` 在 `status.isNewTransaction() == true` 时不再受全局 `isActualTransactionActive()` 影响，未提交关闭与显式 `commit()` / `rollback()` 均通过统一的乱序同步补偿执行底层提交/回滚、解绑 `ConnectionHolder` 并清理 `resume()` 恢复的过期同步快照；同源加入型事务在外层提前结束时调用 `commit()` 亦严格抛出 `IllegalTxStateException`。
  - 新增 `SyncOwnerMarker` 与异源活跃事务检测：阻止在 `primary → order → primary(join)` 跨库交错重入时将外层库的 `afterCommit` / `afterCompletion` 错挂到内层异源事务的 `TransactionSynchronization` 列表或误读异源隔离级别。
- **修复自定义带 `@Qualifier` 副库客户端导致主库 `@Primary JoyaClient` 退让串库问题（P0-1）**：
  - `JoyaAutoConfiguration.joyaClient` 改为仅在已存在名为 `joyaClient`、标记 `@Primary` 或无任何限定符的主 `JoyaClient` Bean 时才退让。
- **支持无数据库微服务自动退让（P0-3）**：
  - `JoyaAutoConfiguration` 新增 `OnJoyaDataSourceAvailableCondition`（`REGISTER_BEAN` 阶段）：排除 `DataSourceAutoConfiguration` 且未显式配置自管数据源的服务在启动期优雅跳过。
- **消除 `JoyaDataSourceProperties` 非容器 Bean 裸 `NullPointerException` 与 `hikari` 拼写静默忽略（P0-4）**：
  - `JoyaDataSourceProperties` 解除对 `DataSourceProperties`（`InitializingBean`）的继承，清理不支持的 JNDI/XA IDE 元数据污染，漏配 `.url` 时抛出指明属性路径的 `IllegalStateException`；`hikari` 子属性绑定启用 `NoUnboundElementsBindHandler` 对未知/拼错属性快速失败，补齐 `hasCustomConnectionConfig` 对 `type`/`hikari` 的告警。
- **补齐结果集拉取期与流式迭代期 `SQLException` 的异常翻译（P1-1）与 Spring 6 默认策略对齐（P1-2）**：
  - `SingleRowRecordExtractor`、`ListRecordExtractor`、`ExecutionKernel.queryOne` 与 `ResultSetSpliterator` 统一接入 `SqlExceptionTranslator`，确保游标拉取超时等异常在 Spring 下转换为 `DataAccessException`。
  - `SpringSqlExceptionTranslator` 对齐 Spring 6 `JdbcAccessor` 默认使用零连接开销的 `SQLExceptionSubclassTranslator`（仅存在自定义 `sql-error-codes.xml` 时才启用错误码探测），消除连接池耗尽故障期的二次借连接阻塞。
- **扩展点支持 Spring `@Order` / `Ordered` 排序与自定义无值 `@Qualifier` 隔离（P1-3），命名客户端兼容 Spring 6 AOT（P1-4 & P2-1）**：
  - `JoyaExtensionPointResolver` 支持识别 `@Bean` 方法与类级 `@Order` 及 `org.springframework.core.Ordered`，不再将标注无值自定义 `@Qualifier` 元注解的专用 Bean 误判为全局候选。
  - `JoyaNamedClientsAutoConfiguration` 改用 `factoryBeanName + factoryMethodName` 注册命名 `JoyaClient`，原生通过 Spring 6 AOT 代码生成；`SpringTxSession` 将外层 `TransactionTimedOutException` 统一桥接为 `TxTimeoutException`，`validateConfiguration` 统一采用 `matchesDataSource`。

### Changed（行为与契约变更）
- **移除 `SqlRewriteContext` 与 `SqlExecutionContext` 中的弱类型 `attributes` 映射，收敛为纯强类型 `record`**：
  - **Breaking**：`SqlRewriteContext` 收敛为不可变 `record` 并移除从未有写入入口的 `attributes()` / `attribute(String)` 及对应构造重载，彻底消除 `UpsertPlanner` 预探测门禁与实际改写上下文的潜在分叉风险。
  - **Breaking**：`SqlExecutionContext` 移除 `attributes()`、`ATTR_BATCH` 与 `ATTR_BATCH_ROWS`，将批处理总行数提升为一等强类型字段 `int batchRows()`（单条执行为 `-1`），实现全观测链路零 `HashMap` 分配与零装箱。

## [1.0.0] - 2026-11-15

### Added（新增能力）
- **方言感知的原生 SQL 命名参数绑定（`SqlOps` + `NamedSqlCompiler`）**：
  - `joya.sql(...)` 新增 `bind(name, value)`、`bindMap(Map)` 与 `bindBean(bean)`，支持 `:name` 命名占位符（自动跳过字符串字面量、注释与 PostgreSQL `::type` 类型转换），非空集合与数组自动展开为 `?, ?, ...`。
- **局部不可变派生配置视图（`DataOps.withSettings`）**：
  - `JoyaSettings` 新增 `toBuilder()`，`DataOps` 新增 `withSettings(UnaryOperator<JoyaSettings>)`；`JoyaClient` 派生视图共享底层连接源与元数据缓存，`Tx` 派生视图自动受当前事务剩余 deadline 超时钳制。
- **查询、分页与仓储门面易用性增强**：
  - `PageResult` 新增 `<R> PageResult<R> map(Function)` 转换方法；`SortCondition` 新增基于类型化方法引用 `IGetter` 的 `SortCondition.asc(...)` / `desc(...)` 工厂；`WhereCriterion` 补充 `rangeIfPresent`、`eqIfNotBlank`、`neIfNotBlank`、`startsWithIfNotBlank`、`endsWithIfNotBlank`、`notInChunked`；`JoyaMapper` 补齐 `saveAll`、`patchAll`、`findPageByCondition`、`existsByCondition`、`countByCondition` 等快捷方法。
- **Spring Boot 3 深度集成、容器数据源复用与可观测性（`joya-spring-boot-starter`）**：
  - 默认自动装配惰性 `SpringSqlExceptionTranslator`，统一翻译为 Spring `DataAccessException` 异常体系。
  - `joya.datasources` 支持通过 `data-source-bean` / `transaction-manager-bean` 复用容器既有 Bean，自动为扩展数据源注册带 `@Qualifier("<name>")` 的 `JoyaClient` Bean（与同名 `DataSource` 或用户自定义 Bean 自动避让）。
  - 兼容绑定了 `DataSource` 的 `JpaTransactionManager` 共享事务连接与外层超时 deadline，并在 `TxStarter` 提供 `requiresNew()` 支持在外层托管事务内开启独立新事务。
  - 扩展点自动发现新增 `TableNameResolver` 与 `Executor.Factory`（支持 `@Qualifier` 按数据源路由）；新增 `joya.slow-sql-threshold-ms` 慢 SQL `WARN` 告警与可选 `spring-boot-actuator` 旁路数据源健康检查 `joyaHealthContributor`。

### Security（安全加固）
- **修复多租户场景下 `EntityOps.save` / `saveIgnoreNull` 的跨租户覆写风险**：
  - `UpsertPlanner.save` / `saveAll` 的计划期门禁改为「本实体 + 本表 + `SELECT` / `INSERT` / `UPDATE` 三操作任一存在匹配改写器」才回退（口径与 Performance 段一致）。命中时回退到受行级 `WHERE` 谓词保护的 `existsById` + `insert` / `updateByPrimaryKey` 路径，杜绝通过原生冲突更新覆盖其他租户同主键数据；只处理其他实体或其他操作的 `SqlRewriter` 不再阻断原生 UPSERT。
  - `StatementPreparer` 移除“将内层 `SqlNode.Insert` 改写新增列静默并入 `SqlNode.Upsert.updateColumns`”的隐式逻辑：若改写器未显式重写外层 `SqlNode.Upsert` 却修改了内层 `SqlNode.Insert`（包括直接调用 `ExecutionKernel.update` / `batchExecute` 传入 `Upsert` 语句的场景），现在会立即抛出自解释 `SqlRewriteException`。
- **关闭 `ScriptRunner` 在 `DEBUG` 级别下的结果集明文日志输出**：
  - `ScriptRunner.printResults` 不再打印 `SELECT` 结果集的列名与单元格内容，仅输出 `SQL script result[rows=?, cols=?]` 摘要，与语句指纹脱敏策略保持一致。

### Fixed（缺陷修复）
- `joya-spring-boot-starter` 的扩展点发现不再静默跳过 `FactoryBean` 形式的 Bean：类型探测允许 eager init，且单值扩展点在 Bean 创建中返回惰性代理（E-4）。
- 开启 `joya.sql-log-print-args` 打印明文参数时，按 `joya.sql-log-redact-patterns`（默认覆盖 password/passwd/secret/token/credential）对敏感列脱敏，非法正则启动期失败。
- **时间类型换算统一为“同一时刻”语义（E-2）**：
  - `ConvertUtils` 将 `OffsetDateTime` / `ZonedDateTime` 转 `LocalDateTime` / `LocalDate` / `LocalTime` 时改用 `atZoneSameInstant(ZoneId.systemDefault())`，不再直接调用 `toLocalDateTime()` 丢弃偏移（此前 UTC `10:00` 在 `+08` 环境下会被当成 `10:00` 而非 `18:00`）。
  - `SqlDataUtils` 读取 `OffsetDateTime` 列时优先经 JDBC 4.2 `getObject(index, OffsetDateTime.class)` 直读，保留列内原始偏移（H2 `TIMESTAMP WITH TIME ZONE` 的 `+09:00` 可原样返回）；仅当驱动不支持时才回退 `Timestamp` 路径（该回退只能以 JVM 默认时区表示）。
- **事务 deadline 在批量分片与脚本执行中逐片/逐条重检（E-1）**：
  - `JdbcExecutor.batchExecute` 在每次分片 flush 前重新读取 `ConnectionProvider.queryTimeoutSeconds()`；`ScriptRunner` 新增 `(Connection, DbType, IntSupplier)` 构造器，在每条脚本语句执行前重检剩余秒数（`<= 0` 视为不限时，避免 `setQueryTimeout(0)` 被驱动解释为“无限”）。
- **Spring Boot 自动配置顺序与空事务管理器回退（R-M3）**：
  - `JoyaAutoConfiguration` 通过 `@AutoConfiguration(afterName = ...)` 明确排在 `DataSourceAutoConfiguration`、`TransactionAutoConfiguration`、`HibernateJpaAutoConfiguration` 之后，消除“主库 DataSource / 事务管理器尚未装配完成即解析”的时序窗口。
  - `JoyaTransactionManagerResolver` 在容器内无 `PlatformTransactionManager` 时输出 info 日志（说明 Joya 回退纯 JDBC 引擎、`@Transactional` 连接共享关闭），不再静默。

### Performance（性能）
- `save` / `saveAll` 的原生 UPSERT 放行门禁由「是否注册了任意 `SqlRewriter`」细化为「本实体、本表在 `SELECT` / `INSERT` / `UPDATE` 上是否均无匹配改写器」：只作用于其他实体或其他操作的改写器不再让全库批量 UPSERT 退化为先查后写。
- **参数绑定在已知方言时不再探测驱动（R-M1）**：
  - `ParameterBinder` 新增 `DbType` 重载并把方言透传到 `bindRawValue`，`isOracle` 在方言已知时直接判定；仅未知方言才回退 `DatabaseMetaData` 探测与 `WeakHashMap` 缓存，消除 Oracle 探测路径上的全局 `synchronized` 热锁。批量绑定同样按分片传入 `DbType`。

### Changed（行为与契约变更）
- **`EntityListener` 收敛为实体自实现的零参前置钩子**：
  - 移除全局 `EntityLifecycle`，`EntityListener` 精简为零项目内外部依赖的 `prePersist()` / `preUpdate()` 默认方法，由实体或公共 `BaseEntity` 自实现并在快照前触发（未实现该接口的实体在原生 UPSERT 下零额外探测开销）。
- **分页执行可观测性升级为“物理执行主语句 + 逻辑双视图”（向后兼容构造器签名）**：
  - `SqlExecutionContext.statement()` 的契约统一修正为**实际送入 JDBC 执行器的物理语句**（包含方言 `LIMIT/OFFSET` 或 `OFFSET ... FETCH` 分页包装与 `COUNT(*)` 包装），消除默认 SQL 日志与慢查询监听的分页盲区。
  - `SqlExecutionContext` 新增 `PaginationView` 组件及 `inPage()`、`logicalStatement()`、`offset()`、`limit()` 访问器（保留原三参构造器兼容既有调用点）；需要访问结构化 AST 的监听器请读取 `ctx.logicalStatement().ast()`。
  - 不支持行级分页的方言（如 `Dialect.HIVE` / `PaginationStyle.UNSUPPORTED`）现在与 `countSql` 一致，在进入 `ExecutionObserver` 前立即抛出 `UnsupportedOperationException`（不再触发 `SqlExecutionListener.onError`）。
  - `joya-spring-boot-starter` 内置 `joyaSqlLogListener` 在分页执行时自动附带 `| page=[offset,limit]` 坐标。
- **`DataOps.script` 切换为方言感知词法切分器 `SqlScriptSplitter`**：
  - 保留轻量逃生舱定位（不经过 `SqlRewriter` 与 `SqlExecutionListener`），切分实现由逐行 `contains(";")` 升级为复用 `SqlFormatUtils` 词法规则的整脚本前置切分，支持注释、跨行字符串、PostgreSQL 美元引号、SQL Server 方括号标识符内的分号及行首 `@DELIMITER` 指令；未闭合字面量/块注释与缺失结束分隔符的脚本将在执行任何 SQL 前携带 1 基行号快速失败。
- **Spring Boot Starter 依赖治理与自解释错误增强**：
  - `joya-spring-boot-starter` 保持不绑定特定连接池的轻量旁路定位，改由 `spring-boot-dependencies` BOM 统一管理 Spring 依赖版本，移除手写 `<springframework.version>` 与 `joya-core` 中未使用的 `ojdbc8` 可选依赖。
  - 当自管数据源未显式配置 `.type` 且 classpath 缺少受支持的连接池（如 HikariCP）时，`JoyaDataSourceFactory` 立即抛出指明配置路径与依赖坐标指引的 `IllegalStateException`。
