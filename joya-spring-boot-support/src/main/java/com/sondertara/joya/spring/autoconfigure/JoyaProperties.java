package com.sondertara.joya.spring.autoconfigure;

import com.sondertara.joya.core.config.JoyaSettings;
import com.sondertara.joya.core.config.QuoteStyle;
import com.sondertara.joya.core.kernel.statement.DbType;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.NestedConfigurationProperty;

import javax.sql.DataSource;
import java.util.ArrayList;
import java.util.List;

/**
 * Joya Spring Boot 配置项（纯绑定载体：只负责属性读取、单库覆写与绑定期校验，
 * 不承担到内核领域对象的转换；转换见 {@link JoyaSettingsFactory}）：
 * <ul>
 *   <li>主库通过 {@code joya.primary.*} 配置（默认 {@code use-spring=true} 直接复用 {@code spring.datasource.*}，也可设为 {@code false} 独立配置连接）；</li>
 *   <li>扩展数据源通过 {@code joya.datasources} 数组统一配置连接参数与单库可选的 Joya 参数覆写。</li>
 * </ul>
 */
@ConfigurationProperties(prefix = "joya")
public class JoyaProperties {

    /** 全局开关，默认开启。 */
    private boolean enabled = true;

    /** 是否开启内置 SQL 执行日志监听器，默认关闭。 */
    private boolean sqlLog = false;

    /** 开启 SQL 日志时是否打印明文参数，默认关闭（仅输出参数个数脱敏占位）。 */
    private boolean sqlLogPrintArgs = false;

    /**
     * 开启明文参数日志时按参数逻辑名匹配的脱敏正则；命中即把值替换为 {@code ***}。
     * 默认覆盖 password / passwd / secret / token / credential 等常见敏感列，避免开日志即泄露凭据。
     */
    private List<String> sqlLogRedactPatterns = new ArrayList<>(
            List.of("(?i).*(password|passwd|secret|token|credential|api[_-]?key|access[_-]?key|private[_-]?key).*"));

    /** 慢 SQL 警告阈值（毫秒）；大于 0 时即便未开启全量 {@code sql-log}，耗时达到或超过该值的语句也会以 WARN 级别输出（{@code <= 0} 表示不启用）。 */
    private long slowSqlThresholdMs = 0L;

    /** 默认查询超时秒数（{@code 0} 表示不限制，负数抛 {@link IllegalArgumentException}）。 */
    private int queryTimeoutSeconds = 0;

    /** 批量保存/更新分片大小（默认 1000）。 */
    private int batchSize = JoyaSettings.DEFAULT_BATCH_SIZE;

    /** 单条 IN / NOT IN 及具名集合展开上限与自动分片步长（默认 1000）。 */
    private int maxInClauseSize = JoyaSettings.DEFAULT_MAX_IN_CLAUSE_SIZE;

    /** 联表最大表数限制（默认 10）。 */
    private int maxJoinTable = JoyaSettings.DEFAULT_MAX_JOIN_TABLE;

    /** 列名大写开关。 */
    private boolean columnUppercase = false;

    /** 表名大写开关。 */
    private boolean tableUppercase = false;

    /** 显式指定固定数据库方言（为空时按 DataSource 惰性探测并缓存）。 */
    private DbType dialect;

    /** 动态路由数据源模式（每次按当前连接解析方言），默认 false。 */
    private boolean dynamicDialect = false;

    /** 标识符引用风格（默认不引用；MySQL 保留字场景可设为 BACKTICK）。 */
    private QuoteStyle quoteStyle = QuoteStyle.NONE;

    /** 主数据源配置（单数对象，天然唯一，默认复用 Spring 原生 {@code spring.datasource}）。 */
    @NestedConfigurationProperty
    private PrimaryDataSourceProperties primary = new PrimaryDataSourceProperties();

    /** 扩展数据源列表（数组形式，支持 IDE 直接补全每个元素的属性）。 */
    private List<JoyaDataSourceProperties> datasources = new ArrayList<>();

    /** Micrometer Observation 链路追踪与指标桥接配置（仅当 classpath 存在 ObservationRegistry 时生效）。 */
    @NestedConfigurationProperty
    private ObservationProperties observation = new ObservationProperties();

    // ===== Getters & Setters =====

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public boolean isSqlLog() {
        return sqlLog;
    }

    public void setSqlLog(boolean sqlLog) {
        this.sqlLog = sqlLog;
    }

    public boolean isSqlLogPrintArgs() {
        return sqlLogPrintArgs;
    }

    public void setSqlLogPrintArgs(boolean sqlLogPrintArgs) {
        this.sqlLogPrintArgs = sqlLogPrintArgs;
    }

    public List<String> getSqlLogRedactPatterns() {
        return sqlLogRedactPatterns;
    }

    public void setSqlLogRedactPatterns(List<String> sqlLogRedactPatterns) {
        this.sqlLogRedactPatterns = sqlLogRedactPatterns == null
                ? new ArrayList<>()
                : new ArrayList<>(sqlLogRedactPatterns);
    }

    public long getSlowSqlThresholdMs() {
        return slowSqlThresholdMs;
    }

    public void setSlowSqlThresholdMs(long slowSqlThresholdMs) {
        if (slowSqlThresholdMs < 0L) {
            throw new IllegalArgumentException("slowSqlThresholdMs must not be negative: " + slowSqlThresholdMs);
        }
        this.slowSqlThresholdMs = slowSqlThresholdMs;
    }

    public int getQueryTimeoutSeconds() {
        return queryTimeoutSeconds;
    }

    public void setQueryTimeoutSeconds(int queryTimeoutSeconds) {
        if (queryTimeoutSeconds < 0) {
            throw new IllegalArgumentException("queryTimeoutSeconds must not be negative: " + queryTimeoutSeconds);
        }
        this.queryTimeoutSeconds = queryTimeoutSeconds;
    }

    public int getBatchSize() {
        return batchSize;
    }

    public void setBatchSize(int batchSize) {
        if (batchSize <= 0) {
            throw new IllegalArgumentException("batchSize must be > 0: " + batchSize);
        }
        this.batchSize = batchSize;
    }

    public int getMaxInClauseSize() {
        return maxInClauseSize;
    }

    public void setMaxInClauseSize(int maxInClauseSize) {
        if (maxInClauseSize <= 0) {
            throw new IllegalArgumentException("maxInClauseSize must be > 0: " + maxInClauseSize);
        }
        this.maxInClauseSize = maxInClauseSize;
    }

    public int getMaxJoinTable() {
        return maxJoinTable;
    }

    public void setMaxJoinTable(int maxJoinTable) {
        if (maxJoinTable <= 0) {
            throw new IllegalArgumentException("maxJoinTable must be > 0: " + maxJoinTable);
        }
        this.maxJoinTable = maxJoinTable;
    }

    public boolean isColumnUppercase() {
        return columnUppercase;
    }

    public void setColumnUppercase(boolean columnUppercase) {
        this.columnUppercase = columnUppercase;
    }

    public boolean isTableUppercase() {
        return tableUppercase;
    }

    public void setTableUppercase(boolean tableUppercase) {
        this.tableUppercase = tableUppercase;
    }

    public DbType getDialect() {
        return dialect;
    }

    public void setDialect(DbType dialect) {
        this.dialect = dialect;
    }

    public boolean isDynamicDialect() {
        return dynamicDialect;
    }

    public void setDynamicDialect(boolean dynamicDialect) {
        this.dynamicDialect = dynamicDialect;
    }

    public QuoteStyle getQuoteStyle() {
        return quoteStyle;
    }

    public void setQuoteStyle(QuoteStyle quoteStyle) {
        this.quoteStyle = quoteStyle == null ? QuoteStyle.NONE : quoteStyle;
    }

    public PrimaryDataSourceProperties getPrimary() {
        return primary;
    }

    public void setPrimary(PrimaryDataSourceProperties primary) {
        this.primary = primary;
    }

    public List<JoyaDataSourceProperties> getDatasources() {
        return datasources;
    }

    public void setDatasources(List<JoyaDataSourceProperties> datasources) {
        this.datasources = datasources;
    }

    public ObservationProperties getObservation() {
        return observation;
    }

    public void setObservation(ObservationProperties observation) {
        this.observation = observation == null ? new ObservationProperties() : observation;
    }

    /**
     * Micrometer Observation 集成配置（{@code joya.observation.*}）。
     */
    public static class ObservationProperties {

        /** 是否在存在 {@code ObservationRegistry} Bean 时自动注册 SQL 观测监听器，默认开启。 */
        private boolean enabled = true;

        /** 是否把物理 SQL 文本作为高基数键值（{@code db.statement}）附加到 Observation，默认关闭以防敏感字面量泄露与标签膨胀。 */
        private boolean includeSql = false;

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public boolean isIncludeSql() {
            return includeSql;
        }

        public void setIncludeSql(boolean includeSql) {
            this.includeSql = includeSql;
        }
    }

    /**
     * 单个数据源配置：内聚纯 JDBC 连接属性（{@code url}、{@code username}、{@code password}、
     * {@code driver-class-name}、{@code type}）与该数据源可选的 Joya 参数覆写（不继承生命周期 Bean
     * {@code DataSourceProperties}，避免非容器 Bean 初始化缺失与不支持的 JNDI/XA 属性污染 IDE 补全）。
     */
    public static class JoyaDataSourceProperties {

        /** 数据源注册名称（如 {@code order}、{@code archive}）。 */
        private String name;

        /** JDBC 连接 URL（自建数据源模式必填）。 */
        private String url;

        /** 数据库用户名。 */
        private String username;

        /** 数据库密码。 */
        private String password;

        /** JDBC 驱动类名（未指定时按 {@code url} 自动推导）。 */
        private String driverClassName;

        /** 显式指定连接池或 {@link DataSource} 实现类（如 {@code HikariDataSource}、{@code DruidDataSource}；未指定时由 Spring Boot {@code DataSourceBuilder} 自动探测）。 */
        private Class<? extends DataSource> type;

        /** 单库查询超时秒数覆写。 */
        private Integer queryTimeoutSeconds;

        /** 单库批量分片大小覆写。 */
        private Integer batchSize;

        /** 单库单条 IN / NOT IN 及具名集合展开上限覆写。 */
        private Integer maxInClauseSize;

        /** 单库联表最大表数限制覆写。 */
        private Integer maxJoinTable;

        /** 单库列名大写开关覆写。 */
        private Boolean columnUppercase;

        /** 单库表名大写开关覆写。 */
        private Boolean tableUppercase;

        /** 单库显式固定数据库方言覆写。 */
        private DbType dialect;

        /** 单库动态方言探测开关覆写。 */
        private Boolean dynamicDialect;

        /** 单库标识符引用风格覆写（{@code null} 表示沿用全局 {@code joya.quote-style}）。 */
        private QuoteStyle quoteStyle;

        /** 单库连接池属性透传绑定（连接池无关；通过 Spring Boot {@code Binder} 严格绑定到目标 {@link DataSource} 实例，如 {@code maximum-pool-size}、{@code max-active}、{@code data-source-properties}）。 */
        private java.util.Map<String, Object> poolProperties = new java.util.LinkedHashMap<>();

        /** 复用 Spring 容器中已存在的 {@link javax.sql.DataSource} Bean 名称（配置后不自建连接池）。 */
        private String dataSourceBean;

        /** 复用 Spring 容器中已存在的 {@link org.springframework.transaction.PlatformTransactionManager} Bean 名称。 */
        private String transactionManagerBean;

        /**
         * 是否为 Joya 自建托管数据源暴露独立的 Spring {@code DataSourceTransactionManager} Bean，
         * 使该数据源支持声明式 {@code @Transactional}（并自动把该客户端切换为 Spring 事务引擎）：
         * <ul>
         *   <li>对扩展库（{@code joya.datasources[i]}）：{@code null} 默认等同 {@code false}，保持旁路零侵入；
         *       设为 {@code true} 时注册非 {@code @Primary} 的 {@code <name>TransactionManager}（带 {@code @Qualifier("<name>")}）；</li>
         *   <li>对自建主库（{@code joya.primary.use-spring=false}）：{@code null} 在容器尚无任何外部
         *       {@code PlatformTransactionManager} 时自动启用，设为 {@code false} 可显式关闭。</li>
         * </ul>
         */
        private Boolean exposeTransactionManager;

        /**
         * 是否将该自建托管数据源纳入 Actuator {@code joyaHealthContributor} 健康检查（仅对 Joya 自建数据源生效，
         * 默认 {@code true}）。非核心归档/报表旁路库可设为 {@code false}，避免其抖动拉低全局 {@code /actuator/health}
         * 状态；该开关不影响 Micrometer 连接池指标（如 HikariCP 的 {@code hikaricp.*}）采集。
         */
        private boolean healthCheck = true;

        public String getName() {
            return name;
        }

        public void setName(String name) {
            this.name = name;
        }

        public String getUrl() {
            return url;
        }

        public void setUrl(String url) {
            this.url = url;
        }

        public String getUsername() {
            return username;
        }

        public void setUsername(String username) {
            this.username = username;
        }

        public String getPassword() {
            return password;
        }

        public void setPassword(String password) {
            this.password = password;
        }

        public String getDriverClassName() {
            return driverClassName;
        }

        public void setDriverClassName(String driverClassName) {
            this.driverClassName = driverClassName;
        }

        public Class<? extends DataSource> getType() {
            return type;
        }

        public void setType(Class<? extends DataSource> type) {
            this.type = type;
        }

        public Integer getQueryTimeoutSeconds() {
            return queryTimeoutSeconds;
        }

        public void setQueryTimeoutSeconds(Integer queryTimeoutSeconds) {
            if (queryTimeoutSeconds != null && queryTimeoutSeconds < 0) {
                throw new IllegalArgumentException("queryTimeoutSeconds must not be negative: " + queryTimeoutSeconds);
            }
            this.queryTimeoutSeconds = queryTimeoutSeconds;
        }

        public Integer getBatchSize() {
            return batchSize;
        }

        public void setBatchSize(Integer batchSize) {
            if (batchSize != null && batchSize <= 0) {
                throw new IllegalArgumentException("batchSize must be > 0: " + batchSize);
            }
            this.batchSize = batchSize;
        }

        public Integer getMaxInClauseSize() {
            return maxInClauseSize;
        }

        public void setMaxInClauseSize(Integer maxInClauseSize) {
            if (maxInClauseSize != null && maxInClauseSize <= 0) {
                throw new IllegalArgumentException("maxInClauseSize must be > 0: " + maxInClauseSize);
            }
            this.maxInClauseSize = maxInClauseSize;
        }

        public Integer getMaxJoinTable() {
            return maxJoinTable;
        }

        public void setMaxJoinTable(Integer maxJoinTable) {
            if (maxJoinTable != null && maxJoinTable <= 0) {
                throw new IllegalArgumentException("maxJoinTable must be > 0: " + maxJoinTable);
            }
            this.maxJoinTable = maxJoinTable;
        }

        public Boolean getColumnUppercase() {
            return columnUppercase;
        }

        public void setColumnUppercase(Boolean columnUppercase) {
            this.columnUppercase = columnUppercase;
        }

        public Boolean getTableUppercase() {
            return tableUppercase;
        }

        public void setTableUppercase(Boolean tableUppercase) {
            this.tableUppercase = tableUppercase;
        }

        public DbType getDialect() {
            return dialect;
        }

        public void setDialect(DbType dialect) {
            this.dialect = dialect;
        }

        public Boolean getDynamicDialect() {
            return dynamicDialect;
        }

        public void setDynamicDialect(Boolean dynamicDialect) {
            this.dynamicDialect = dynamicDialect;
        }

        public QuoteStyle getQuoteStyle() {
            return quoteStyle;
        }

        public void setQuoteStyle(QuoteStyle quoteStyle) {
            this.quoteStyle = quoteStyle;
        }

        public java.util.Map<String, Object> getPoolProperties() {
            return poolProperties;
        }

        public void setPoolProperties(java.util.Map<String, Object> poolProperties) {
            this.poolProperties = poolProperties == null
                    ? new java.util.LinkedHashMap<>()
                    : new java.util.LinkedHashMap<>(poolProperties);
        }

        public String getDataSourceBean() {
            return dataSourceBean;
        }

        public void setDataSourceBean(String dataSourceBean) {
            this.dataSourceBean = dataSourceBean;
        }

        public String getTransactionManagerBean() {
            return transactionManagerBean;
        }

        public void setTransactionManagerBean(String transactionManagerBean) {
            this.transactionManagerBean = transactionManagerBean;
        }

        public Boolean getExposeTransactionManager() {
            return exposeTransactionManager;
        }

        public void setExposeTransactionManager(Boolean exposeTransactionManager) {
            this.exposeTransactionManager = exposeTransactionManager;
        }

        public boolean isHealthCheck() {
            return healthCheck;
        }

        public void setHealthCheck(boolean healthCheck) {
            this.healthCheck = healthCheck;
        }
    }

    /**
     * 主数据源配置：继承 {@link JoyaDataSourceProperties}（与扩展库同构），默认名称为 {@code "primary"}，
     * 默认 {@code useSpring = true} 直接复用 Spring 容器原生 {@link DataSource}。
     */
    public static class PrimaryDataSourceProperties extends JoyaDataSourceProperties {

        /** 是否直接复用 Spring 容器原生的主 {@link DataSource}（默认 true；设为 false 时使用当前节点下的 url/username/password 初始化独立数据源）。 */
        private boolean useSpring = true;

        /**
         * {@code use-spring=true} 且容器存在未匹配主 {@link DataSource} 的关系型 Spring 事务管理器时，
         * 是否默认阻断启动以防止 {@code @Transactional} 静默脱离连接共享（默认 {@code true}；
         * 显式设为 {@code false} 时仅打 {@code WARN} 并退化为纯 JDBC 事务引擎）。
         */
        private boolean strictTransactionBinding = true;

        public PrimaryDataSourceProperties() {
            setName(JoyaClientRegistry.PRIMARY);
        }

        public boolean isUseSpring() {
            return useSpring;
        }

        public void setUseSpring(boolean useSpring) {
            this.useSpring = useSpring;
        }

        public boolean isStrictTransactionBinding() {
            return strictTransactionBinding;
        }

        public void setStrictTransactionBinding(boolean strictTransactionBinding) {
            this.strictTransactionBinding = strictTransactionBinding;
        }
    }
}
