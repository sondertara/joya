# 🧩 服务接入 :id=import

## 引入依赖 :id=dependency

Maven Project（Spring Boot 4）

```xml
<dependency>
    <groupId>com.sondertara.joya</groupId>
    <artifactId>joya-spring-boot-starter</artifactId>
    <version>1.3.0</version>
</dependency>
<!-- 连接池无关：遵循 Spring Boot ORM Starter 惯例传递引入 spring-boot-starter-jdbc（默认自带 HikariCP 开箱即用）与 jakarta.persistence-api，
     可按需排除 HikariCP 或通过 type / pool-properties / data-source-bean 接入 Druid、DBCP2 等任意连接池，额外引入对应数据库驱动即可开箱即用 -->
```

Maven Project（Spring Boot 3）

```xml
<dependency>
    <groupId>com.sondertara.joya</groupId>
    <artifactId>joya-spring-boot3-starter</artifactId>
    <version>1.3.0</version>
</dependency>
```

> **注意**：`joya-spring-boot-starter`（Boot 4）与 `joya-spring-boot3-starter`（Boot 3）**互斥，不可同时引入**；`joya-spring-boot-support` 为内部传递底座无需手动声明；原 `1.2.x` Spring Boot 3 用户升级 `1.3.0` 时请将坐标从 `joya-spring-boot-starter` 切换为 `joya-spring-boot3-starter`。在 **Spring Boot 4** 中使用 `@JoyaTest` 切片测试时，请在 `test` scope 额外引入 `org.springframework.boot:spring-boot-starter-jdbc-test`（或 `spring-boot-jdbc-test`）。

Maven Project（纯 Java）

```xml
<dependency>
    <groupId>com.sondertara.joya</groupId>
    <artifactId>joya-core</artifactId>
    <version>1.3.0</version>
</dependency>
```

## Spring Boot 4 / 3 集成 :id=spring_boot

引入对应版本的 Starter（Boot 4 用 `joya-spring-boot-starter`，Boot 3 用 `joya-spring-boot3-starter`）后，默认复用 Spring 容器原生的 `spring.datasource` 装配主 `@Primary JoyaClient`（同时附带 `@Qualifier("primary")` 或 `joya.primary.name`）与 `JoyaClientRegistry`，并为扩展数据源自动注册 `@Qualifier("<name>") JoyaClient`；如需直接 `@Autowired XxxMapper`，在启动类或配置类按需标注 `@JoyaMapperScan` 即可（默认零包扫描开销）：

```java
@Service
public class UserService {

    @Autowired
    private JoyaClient joya;

    @Autowired
    @Qualifier("order")
    private JoyaClient orderJoya;

    @Autowired
    private JoyaClientRegistry joyaRegistry;

    public Optional<UserAccount> findUser(String name) {
        // 使用流式 DSL
        return joya.from(UserAccount.class)
            .where(w -> w.eq(UserAccount::getUserName, name))
            .one();
    }

    public Optional<UserAccount> findFromOrderDb(String name) {
        // 直接使用按名称注入的客户端或通过 joyaRegistry.get("order") 获取免扫描 JoyaMapper
        return orderJoya.mapper(UserAccountMapper.class)
            .findByUserName(name);
    }
}
```

## 配置说明（主库与多数据源） :id=config

```yaml
spring:
  datasource:
    url: jdbc:mysql://localhost:3306/main_db
    username: root
    password: secret

joya:
  sql-log: true
  sql-log-print-args: false     # 默认只打印参数个数；开启后打印参数值
  sql-log-redact-patterns:      # 按参数逻辑名脱敏（原生位置参数 ? 语句命中敏感标识符时整句位置参数兜底脱敏），命中替换为 ***
    - "(?i).*(password|passwd|secret|token|credential|api[_-]?key|access[_-]?key|private[_-]?key).*"
  slow-sql-threshold-ms: 500    # 慢 SQL 阈值（毫秒）：超阈值语句以 WARN 级别输出
  primary:
    use-spring: true            # 默认 true：复用 spring.datasource；设为 false 时在当前节点下配置独立 url/username/password
    strict-transaction-binding: true  # 默认 true：存在关系型 Spring TM 但与主 DataSource 失配时阻断启动；设为 false 才允许退化纯 JDBC 事务
    batch-size: 2048
  datasources:
    - name: order               # 自建旁路连接池（自动绑定 joya-order 连接池名与 Micrometer 指标）
      url: jdbc:mysql://localhost:3306/order_db
      username: root
      password: secret
      expose-transaction-manager: true  # 可选：暴露 orderTransactionManager 以支持 @Transactional("orderTransactionManager")
      health-check: true        # 默认 true：是否纳入 Actuator joyaHealthContributor；非核心归档库可设为 false
      batch-size: 512
    - name: archive             # 复用容器中已有的 DataSource / PlatformTransactionManager Bean
      data-source-bean: archiveDataSource
      transaction-manager-bean: archiveTxManager
  observation:
    enabled: true               # 存在 Micrometer ObservationRegistry 时自动桥接 SQL 指标与链路追踪
    include-sql: false          # 默认不记录高基数 db.statement
```
