<div align="center">

# Joya

**Lightweight ORM, Type-Safe Fluent SQL DSL, and Explicit Value-Based Transaction Engine for Modern Java**

[![Maven Central](https://img.shields.io/maven-central/v/com.sondertara.joya/joya-core?style=flat-square)](https://central.sonatype.com/namespace/com.sondertara.joya)
[![CI](https://img.shields.io/github/actions/workflow/status/sondertara/joya/ci.yml?branch=main&style=flat-square&label=CI)](https://github.com/sondertara/joya/actions/workflows/ci.yml)
[![JDK](https://img.shields.io/badge/JDK-17%2B-007396?style=flat-square)](https://openjdk.org/)
[![Spring Boot](https://img.shields.io/badge/Spring%20Boot-3.x%20%7C%204.x-6DB33F?style=flat-square)](https://spring.io/projects/spring-boot)
[![License](https://img.shields.io/github/license/sondertara/joya?style=flat-square)](https://www.apache.org/licenses/LICENSE-2.0)

**English** | [简体中文](README.zh-CN.md) | [AI / LLM Guide (`llms.txt`)](llms.txt) | [Quick Start](docs/quick_start.md) | [Changelog](CHANGELOG.md)

</div>

---

**Joya** is a modern, lightweight ORM and type-safe SQL DSL for **Java 17+** and **Spring Boot 4 / 3**. It combines a **single unified `DataOps` contract**, **zero-codegen Lambda SQL queries with Java `record` projections**, **explicit value-based transactions (`Tx`) with zero `ThreadLocal` leaks**, and **first-class JPA `@Convert` & `@Version` optimistic locking** — working seamlessly either as your primary ORM or as a sidecar multi-DataSource layer alongside MyBatis / JPA.

## At a Glance

```java
import static com.sondertara.joya.core.query.dsl.Exprs.*;

// 1. Type-safe 3-stage query DSL -> Java Record projection + 0-based pagination
public record OrderUserVO(Long orderId, BigDecimal amount, String userName) {}

PageResult<OrderUserVO> page = joya.from(Order.class)
    .leftJoin(Order::getUserId, User::getId)
    .where(w -> w.eq(User::getStatus, 1)
                 .gteIfPresent(Order::getAmount, minAmount)
                 .containsIfNotBlank(User::getName, keyword))
    .orderByDesc(Order::getId)
    .select(Order::getId, Order::getAmount, User::getName)
    .page(OrderUserVO::new, PageRequest.of(0, 10));

// 2. Explicit value-based transaction (1 Tx = 1 Connection, zero ThreadLocal magic)
Long orderId = joya.txCall(tx -> {
    Long id = tx.of(Order.class).insert(order).generatedKey(Long.class);
    try {
        tx.savepoint(sp -> sp.of(Coupon.class).insert(coupon));
    } catch (RuntimeException ignored) {
        // Rolled back to savepoint only; outer order commit remains intact
    }
    tx.afterCommit(() -> eventBus.publishOrderCreated(id));
    return id;
});
```

---

## Why Joya?

| Capability | Joya | Hibernate / Spring Data JPA | MyBatis / MyBatis-Plus | jOOQ |
| :--- | :--- | :--- | :--- | :--- |
| **Code generation required?** | **No** (standard JPA annotations + Java Lambdas) | No | Optional / XML mappers | Yes (recommended for full DSL) |
| **Transaction model** | **Explicit value `Tx`** + Spring `@Transactional` interop | `ThreadLocal` proxy | `ThreadLocal` proxy | Explicit / Spring |
| **Virtual Threads / `ForkJoinPool` safety** | **Safe by design** (no `ThreadLocal` tx; Lambda classloader-isolated) | Proxy / lazy-loading pitfalls | `TCCL` pitfalls in some forks | Safe |
| **Java 17 `record` projection** | **Positional `Record::new`** + `RecordOrderVerifier` guard | Constructor JPQL strings | Manual resultMap / alias | Record mapping |
| **Null-safe dynamic filters** | **Strict non-null by default** + explicit `*IfPresent` | Criteria API boilerplate | Wrapper string/condition flags | Explicit builders |
| **Full-table UPDATE/DELETE guard** | **Blocked by default** (requires `.allowAll()`) | Unrestricted in JPQL | Plugin-dependent | Unrestricted |
| **Primary + Sidecar Multi-DataSource** | **Built-in `JoyaClientRegistry`** (zero global `DataSource` pollution) | Complex multi-EMF setup | ThreadLocal routing proxy | Manual DSLContext wiring |
| **AI Coding Readiness** | **`llms.txt` in repo & JAR (`META-INF/joya/llms.txt`)** | Large surface area | Fragmented XML + Wrapper | Large generated API |

---

## Key Features

- **Unified `DataOps` Contract**: Both `JoyaClient` (auto-commit) and `Tx` (explicit transaction) implement `DataOps`. Write domain/repository methods against `DataOps` once and run them identically inside or outside transactions via `from(...)`, `of(...)`, `sql(...)`, and `mapper(...)`.
- **Three-Stage Type-Safe Query DSL (`from -> filter -> [select] -> terminal`)**: One consistent flow covers full entities, partial-column entity hydration, single-column lists, cross-table positional `Record::new` projections (with compile-time arity/type checks and runtime `RecordOrderVerifier`), `GROUP BY` / `HAVING` aggregates (`Exprs.*`), self-joins with type-safe aliases, auto-projected DTOs, and 0-based `PageResult<T>`.
- **First-Class Standard JPA `@Convert` & `@Version` Optimistic Locking**: Dual-stack `jakarta.persistence.*` and `javax.persistence.*` support with pre-bound `MethodHandle` hot paths (no reflection overhead in row mapping) and `Instant` JDBC compatibility. `@Version` handles initial `0` write-back on insert, exact per-row batch verification (`batchExecuteExact`), two-phase in-memory version advancement, versioned entity deletion, and safe upsert fallback.
- **Explicit Value-Based Transactions (`Tx`)**: `1 JoyaClient = 1 DataSource`, `1 Tx = 1 Connection`. Supports nested `savepoint` / `savepointCall`, `afterCommit` / `afterCompletion` hooks, `requiresNew()`, deadlock backoff retries (`retryOnDeadlock`), and owner-thread safety guards — while participating seamlessly in Spring `@Transactional` when running on Spring Boot.
- **Safe Defaults Against Footguns**: `WhereCriterion` comparison methods (`eq`, `gt`, `in`, ...) reject `null` / empty collections immediately so broken dynamic queries never silently degrade into unfiltered scans; optional predicates use explicit `*IfPresent` / `*IfNotBlank` / `*IfNotEmpty`. `EntityUpdate` and `EntityDelete` require a non-empty `WHERE` clause unless `.allowAll()` is explicitly called.
- **Single-Pass AST 2.0 Compiler & Unbypassable Observability**: Queries and entity DML build typed `AstStatement` trees, pass through composable AST `SqlRewriter` plugins (tenant filters, soft deletes), and render in a single streaming pass via `SqlRenderer` with render-time `TableNameResolver` (sharding / schema switching). Every execution flows through `ExecutionKernel` and `SqlExecutionListener` (slow SQL warnings, sensitive arg masking, Micrometer `ObservationRegistry`).
- **Spring Boot 4 / 3 Primary ORM & Sidecar Multi-DataSource**: `joya-spring-boot-starter` (Boot 4) and `joya-spring-boot3-starter` (Boot 3) are pool-agnostic (following Spring Boot ORM starter conventions by bundling `spring-boot-starter-jdbc` and `jakarta.persistence-api` out of the box), order automatically after `Flyway` / `Liquibase`, support primary + sidecar `DataSource` pools (auto-detecting HikariCP, Druid, DBCP2, Tomcat JDBC, or explicit `type` + `pool-properties`, with Actuator health & optional Hikari Micrometer metrics), zero-scan `JoyaMapper` + optional `@JoyaMapperScan`, and a lightweight `@JoyaTest` slice annotation.
- **Broad Dialect Coverage**: Auto-detects MySQL, MariaDB, TiDB, OceanBase, PostgreSQL, H2, SQLite, Oracle, DM, SQL Server, DB2, ClickHouse, Kingbase, GaussDB, and more.

---

## Built for AI-Assisted Development

Joya is designed to minimize LLM hallucinations when used with **Claude Code**, **Cursor**, **Antigravity**, **GitHub Copilot**, and **Codex**:

- **Standard [`llms.txt`](llms.txt)** at the repository root — concise, high-signal API reference, anti-hallucination rules, and compilable idioms ready for online agents and Context7.
- **Offline JAR-Bundled AI Context**: The exact same `llms.txt` is automatically packaged at `META-INF/joya/llms.txt` inside both `joya-core.jar` and `joya-core-sources.jar` (namespaced to avoid Fat-JAR / Shade collisions), so air-gapped enterprise environments and local `.m2` agents get version-matched guidance offline.
- **Guardrailed Facade Javadocs**: Core interfaces (`DataOps`, `Query`, `WhereCriterion`, `EntityOps`, `Tx`) document key contracts directly on the class headers for IDE / LSP / Javadoc MCP discovery.

---

## Installation

Requirements: **JDK 17+** (`joya-spring-boot-starter` targets **Spring Boot 4.x**; `joya-spring-boot3-starter` targets **Spring Boot 3.x**; entity annotations support both `jakarta.persistence.*` and `javax.persistence.*` with no Spring Data JPA dependency).

> **Important**: `joya-spring-boot-starter` (Boot 4) and `joya-spring-boot3-starter` (Boot 3) are **mutually exclusive** — include only the one matching your Spring Boot major version. `joya-spring-boot-support` is an internal transitive foundation and does not need to be declared directly. Spring Boot 3 users upgrading from `1.2.x` to `1.3.0` must switch the artifact from `joya-spring-boot-starter` to `joya-spring-boot3-starter`.

### Spring Boot 4 (Maven & Gradle)

```xml
<dependency>
    <groupId>com.sondertara.joya</groupId>
    <artifactId>joya-spring-boot-starter</artifactId>
    <version>1.3.0</version>
</dependency>
<!-- Pool-agnostic: follows Spring Boot ORM starter conventions by transitively including spring-boot-starter-jdbc (HikariCP by default) and jakarta.persistence-api.
     Exclude HikariCP or use type / pool-properties / data-source-bean for Druid, DBCP2, or any DataSource; add your JDBC driver and start coding. -->
```

```kotlin
implementation("com.sondertara.joya:joya-spring-boot-starter:1.3.0")
```

### Spring Boot 3 (Maven & Gradle)

```xml
<dependency>
    <groupId>com.sondertara.joya</groupId>
    <artifactId>joya-spring-boot3-starter</artifactId>
    <version>1.3.0</version>
</dependency>
```

```kotlin
implementation("com.sondertara.joya:joya-spring-boot3-starter:1.3.0")
```

### Pure Java / No Spring (Maven & Gradle)

```xml
<dependency>
    <groupId>com.sondertara.joya</groupId>
    <artifactId>joya-core</artifactId>
    <version>1.3.0</version>
</dependency>
```

```kotlin
implementation("com.sondertara.joya:joya-core:1.3.0")
```

---

## Spring Boot 4 / 3 & Multi-DataSource

### 1. Configuration (`application.yml`)

- **Single DataSource (Zero Config)**: Configure `spring.datasource.*` and inject `JoyaClient` directly.
- **Multi-DataSource**: Customize the primary client under `joya.primary` and declare sidecar clients under `joya.datasources` (either pool-agnostic self-managed `DataSource` pools via `url`/`type`/`pool-properties` or existing Spring `DataSource` beans):

```yaml
spring:
  datasource:
    url: jdbc:mysql://localhost:3306/main_db
    username: root
    password: secret

joya:
  sql-log: true
  sql-log-print-args: false          # Prints arg count by default; masks password/secret/token when enabled
  slow-sql-threshold-ms: 500         # Emits WARN on slow SQL even when sql-log is disabled
  batch-size: 1000
  max-in-clause-size: 1000           # Single IN/NOT IN & named collection cap / chunk step (default 1000)
  primary:
    use-spring: true                 # Reuses spring.datasource; set false to manage an independent primary pool
    batch-size: 2048
    max-in-clause-size: 1000
  datasources:
    # Option A: Self-managed sidecar pool (pool-agnostic, no global DataSource pollution; auto Actuator health & optional Hikari metrics)
    - name: order
      url: jdbc:mysql://localhost:3306/order_db
      username: root
      password: secret
      expose-transaction-manager: true   # Exposes @Qualifier("order") orderTransactionManager
      batch-size: 512
      max-in-clause-size: 500
      query-timeout-seconds: 15
    # Option B: Reuse existing Spring DataSource / PlatformTransactionManager beans
    - name: archive
      data-source-bean: archiveDataSource
      transaction-manager-bean: archiveTxManager
  observation:
    enabled: true                    # Auto-bridges Micrometer ObservationRegistry when present
    include-sql: false               # High-cardinality db.statement tag off by default
```

### 2. Dependency Injection & Dynamic Routing

```java
@Service
public class UserOrderService {

    @Autowired
    private JoyaClient joya;                      // @Primary client

    @Autowired
    @Qualifier("order")
    private JoyaClient orderJoya;                 // Sidecar client

    @Autowired
    private JoyaClientRegistry joyaRegistry;      // Dynamic tenant / shard lookup

    public void queryAcrossDatabases(String tenantDbKey) {
        List<User> users = joya.from(User.class).where(w -> w.eq(User::getStatus, 1)).list();
        List<Order> orders = orderJoya.from(Order.class).where(w -> w.gt(Order::getAmount, 100)).list();

        JoyaClient target = joyaRegistry.find(tenantDbKey).orElseGet(joyaRegistry::primary);
        target.of(User.class).insert(newUser);
    }
}
```

### 3. Seamless Spring `@Transactional` Interop & `@JoyaTest`

On any DataSource backed by `DataSourceTransactionManager` or `JpaTransactionManager`, Joya shares the exact same physical JDBC connection with `@Transactional` (and MyBatis / JPA):

```java
@Service
public class OrderService {

    @Autowired private JoyaClient joya;
    @Autowired private OrderMyBatisMapper mybatisMapper;

    @Transactional(rollbackFor = Exception.class)
    public void createOrder(Order order, Coupon coupon) {
        mybatisMapper.insert(order);

        // Automatically joins the active @Transactional connection
        joya.of(Stock.class).update()
            .set(Stock::getCount, order.getRemainStock())
            .where(w -> w.eq(Stock::getSkuId, order.getSkuId()))
            .execute();

        // Savepoint partial rollback + post-commit hook bound to the outer physical commit
        joya.tx(tx -> {
            try {
                tx.savepoint(sp -> sp.of(Coupon.class).insert(coupon));
            } catch (Exception ex) {
                log.warn("Coupon issuance failed, rolled back savepoint only", ex);
            }
            tx.afterCommit(() -> mqProducer.sendOrderCreated(order.getId()));
        });
    }
}
```

Use `@JoyaTest` for lightweight data-layer test slices (similar to `@JdbcTest` — auto-configures DataSource, transactions, Flyway/Liquibase, and Joya while excluding `@Service`/`@Controller` beans and rolling back each test by default). On **Spring Boot 4**, add `org.springframework.boot:spring-boot-starter-jdbc-test` (or `spring-boot-jdbc-test`) in `test` scope because Boot 4 modularizes JDBC test slices; on **Spring Boot 3**, the standard `spring-boot-starter-test` is sufficient.

---

## Core Usage Guide

### 1. Client Creation & Derived Views (`withSettings`)

```java
JoyaClient joya = JoyaClient.create(dataSource);

// Zero-pollution derived view sharing the underlying DataSource & metadata cache
DataOps fastOps = joya.withSettings(s -> s.toBuilder()
    .queryTimeoutSeconds(3)
    .batchSize(500)
    .build());
```

### 2. Type-Safe Query DSL (`from`)

```java
import static com.sondertara.joya.core.query.dsl.Exprs.*;

// 1. Full entities with optional dynamic filters
List<User> users = joya.from(User.class)
    .where(w -> w.eq(User::getStatus, 1).containsIfNotBlank(User::getName, keyword))
    .orderByDesc(User::getId)
    .list();

// 2. Partial columns hydrated into entity (single-table or joined)
List<Order> orders = joya.from(Order.class)
    .join(Order::getUserId, User::getId)
    .where(w -> w.eq(User::getName, "Alice"))
    .select(Order::getId, Order::getAmount)
    .list(Order.class);

// 3. Single column
List<String> names = joya.from(User.class)
    .where(w -> w.eq(User::getStatus, 1))
    .select(User::getName)
    .list();

// 4. Grouping & aggregation (Exprs.max / min / sum / avg / count / countDistinct)
public record DeptStat(String deptName, Integer maxAge, Long total) {}

List<DeptStat> stats = joya.from(User.class)
    .join(User::getDeptId, Dept::getId)
    .groupBy(Dept::getName)
    .having(h -> h.gt(count(), 5L))
    .orderByDesc(max(User::getAge))
    .select(Dept::getName, max(User::getAge), count())
    .list(DeptStat::new);

// 5. Self-join / multi-alias join + column comparison + type-safe aliases
List<OrderVO> orderVOs = joya.from(Order.class)
    .leftJoin(Order::getBuyerId, User::getId, "buyer")
    .leftJoin(Order::getSellerId, User::getId, "seller")
    .where(w -> w.gt(col("buyer", User::getLevel), col("seller", User::getLevel)))
    .select(
        Order::getId,
        col("buyer", User::getName).as(OrderVO::getBuyerName),
        col("seller", User::getName).as(OrderVO::getSellerName))
    .list(OrderVO.class);

// 6. Auto-projected DTO without select(...)
List<UserBrief> briefs = joya.from(User.class)
    .where(w -> w.eq(User::getStatus, 1))
    .list(UserBrief.class);

// 7. Terminal aggregates
long count = joya.from(User.class).where(w -> w.eq(User::getStatus, 1)).count();
boolean exists = joya.from(User.class).where(w -> w.eq(User::getEmail, email)).exists();
Optional<Integer> maxAge = joya.from(User.class).max(User::getAge);
```

### 3. Parameterized Native SQL (`sql`)

Supports positional `?` and dialect-aware named `:param` placeholders (automatically skips string literals, SQL comments, and PostgreSQL `::type` casts; expands non-empty collections in `IN (:ids)`):

```java
// Positional parameters
List<OrderUserVO> topOrders = joya.sql(
        "SELECT o.id AS order_id, o.amount, u.name AS user_name " +
        "FROM t_order o JOIN t_user u ON o.user_id = u.id WHERE o.status = ?", 1)
    .list(OrderUserVO.class);

// Named parameters + Collection expansion
List<User> matched = joya.sql("SELECT * FROM t_user WHERE status = :status AND id IN (:ids)")
    .bind("status", 1)
    .bind("ids", List.of(101L, 102L, 103L))
    .list(User.class);

// Bean binding + scalar count
long total = joya.sql("SELECT COUNT(*) FROM t_user WHERE dept_id = :deptId")
    .bindBean(queryDTO)
    .count();
```

### 4. Entity Writes, `@Convert`, `@Version` & `EntityListener` (`of`)

```java
public abstract class AuditableEntity implements EntityListener {
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;

    @Override
    public void prePersist() {
        LocalDateTime now = LocalDateTime.now();
        this.createdAt = now;
        this.updatedAt = now;
    }

    @Override
    public void preUpdate() {
        this.updatedAt = LocalDateTime.now();
    }
}
```

```java
// Single / batch write & Upsert (auto writes back generated keys & @Version)
MutationResult res = joya.of(User.class).insert(user);
joya.of(User.class).patch(partialUser);              // Updates non-null columns only
joya.of(User.class).saveAll(users);                  // Native batch UPSERT when supported

// Guarded fluent column updates / deletes (non-empty WHERE required unless .allowAll())
joya.of(User.class).update()
    .set(User::getStatus, 0)
    .incr(User::getRetryCount, 1)
    .where(w -> w.lt(User::getLastLoginAt, expireTime))
    .execute();
```

### 5. Zero-Scan `JoyaMapper` / `@JoyaMapperScan` / `JoyaRepository`

```java
public interface UserAccountMapper extends JoyaMapper<UserAccount> {

    default Optional<UserAccount> findByUserName(String userName) {
        return findByField(UserAccount::getUserName, userName);
    }

    default List<UserAccount> findActiveAdults() {
        return query()
            .where(w -> w.eq(UserAccount::getActive, true).gte(UserAccount::getAge, 18))
            .list();
    }
}

// Option A: Zero-scan proxy on any JoyaClient or Tx (internally cached)
Optional<UserAccount> mainUser = joya.mapper(UserAccountMapper.class).findByUserName("Alice");
Optional<UserAccount> archivedUser = joyaRegistry.get("archive")
    .mapper(UserAccountMapper.class)
    .findByUserName("Alice");

// Option B: Optional Spring Boot @JoyaMapperScan for direct @Autowired injection
@JoyaMapperScan("com.example.user.mapper")
@JoyaMapperScan(basePackages = "com.example.order.mapper", client = "order")
@SpringBootApplication
public class Application {}
```

### 6. Dynamic Filter Protocol (`PageQueryParams`)

Safely adapt REST filter/sort payloads into type-safe queries with strict identifier & entity-metadata whitelisting:

```java
PageResult<User> page = joya.from(User.class)
    .where(w -> w.eq(User::getTenantId, currentTenantId))
    .apply(PageQueryParams.of(request))
    .page(request.toPageRequest());
```

---

## Documentation

- [AI / LLM Compact Reference (`llms.txt`)](llms.txt)
- [简体中文 README](README.zh-CN.md)
- [Quick Start Guide](docs/quick_start.md)
- [Extension Points (`SqlRewriter`, `TableNameResolver`, `SqlExecutionListener`)](docs/architecture/extension-points.md)
- [Explicit Transaction Architecture](docs/architecture/transaction/README.md)
- [Changelog](CHANGELOG.md)

---

## License

Joya is released under the [Apache License 2.0](https://www.apache.org/licenses/LICENSE-2.0).
