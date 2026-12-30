package com.sondertara.joya.core.config;

import org.jspecify.annotations.Nullable;

import java.time.Duration;
import java.util.Objects;

/**
 * 全仓唯一的不可变实例级运行配置（1 {@code JoyaClient} = 1 {@code JoyaSettings}），多数据源下各客户端互不干扰。
 *
 * <p>位于底座包 {@code com.sondertara.joya.core.config}（零其他项目包依赖），使执行内核、单趟渲染器、
 * 具名 SQL 编译器、查询作用域与顶层门面共享同一份唯一真相源：
 * <ul>
 *   <li>{@code queryTimeoutSeconds}：默认查询超时秒数（{@code 0} 表示不限制，负数抛 {@link IllegalArgumentException}）；</li>
 *   <li>{@code batchSize}：批量写入/更新分片大小（默认 {@value #DEFAULT_BATCH_SIZE}，必须大于 {@code 0}）；</li>
 *   <li>{@code maxInClauseSize}：单条 {@code IN} / {@code NOT IN} 及具名集合展开上限与自动分片步长（默认 {@value #DEFAULT_MAX_IN_CLAUSE_SIZE}，必须大于 {@code 0}）；</li>
 *   <li>{@code maxJoinTable}：单次查询最大关联表数量（默认 {@value #DEFAULT_MAX_JOIN_TABLE}，必须大于 {@code 0}）；</li>
 *   <li>{@link NamingPolicy}：纯标识符命名、动态表名解析与引号风格策略。</li>
 * </ul>
 */
public record JoyaSettings(
        int queryTimeoutSeconds,
        int batchSize,
        int maxInClauseSize,
        int maxJoinTable,
        NamingPolicy namingPolicy
) {

    public static final int DEFAULT_BATCH_SIZE = 1000;
    public static final int DEFAULT_MAX_IN_CLAUSE_SIZE = 1000;
    public static final int DEFAULT_MAX_JOIN_TABLE = 10;

    public static final JoyaSettings DEFAULT = new JoyaSettings(
            0,
            DEFAULT_BATCH_SIZE,
            DEFAULT_MAX_IN_CLAUSE_SIZE,
            DEFAULT_MAX_JOIN_TABLE,
            NamingPolicy.DEFAULT
    );

    public JoyaSettings {
        if (queryTimeoutSeconds < 0) {
            throw new IllegalArgumentException("queryTimeoutSeconds must not be negative: " + queryTimeoutSeconds);
        }
        if (batchSize <= 0) {
            throw new IllegalArgumentException("batchSize must be positive: " + batchSize);
        }
        if (maxInClauseSize <= 0) {
            throw new IllegalArgumentException("maxInClauseSize must be positive: " + maxInClauseSize);
        }
        if (maxJoinTable <= 0) {
            throw new IllegalArgumentException("maxJoinTable must be positive: " + maxJoinTable);
        }
        namingPolicy = Objects.requireNonNullElse(namingPolicy, NamingPolicy.DEFAULT);
    }

    public JoyaSettings withQueryTimeoutSeconds(int newQueryTimeoutSeconds) {
        return new JoyaSettings(newQueryTimeoutSeconds, batchSize, maxInClauseSize, maxJoinTable, namingPolicy);
    }

    /**
     * 设置默认查询超时（{@code null} 或 {@link Duration#ZERO} 表示不限制；正值按秒向上取整，至少 1 秒；负值抛异常）。
     */
    public JoyaSettings withQueryTimeout(@Nullable Duration queryTimeout) {
        return withQueryTimeoutSeconds(toTimeoutSeconds(queryTimeout));
    }

    public JoyaSettings withBatchSize(int newBatchSize) {
        return new JoyaSettings(queryTimeoutSeconds, newBatchSize, maxInClauseSize, maxJoinTable, namingPolicy);
    }

    public JoyaSettings withMaxInClauseSize(int newMaxInClauseSize) {
        return new JoyaSettings(queryTimeoutSeconds, batchSize, newMaxInClauseSize, maxJoinTable, namingPolicy);
    }

    public JoyaSettings withMaxJoinTable(int newMaxJoinTable) {
        return new JoyaSettings(queryTimeoutSeconds, batchSize, maxInClauseSize, newMaxJoinTable, namingPolicy);
    }

    public JoyaSettings withNamingPolicy(@Nullable NamingPolicy newNamingPolicy) {
        return new JoyaSettings(queryTimeoutSeconds, batchSize, maxInClauseSize, maxJoinTable, newNamingPolicy);
    }

    public JoyaSettings withColumnUppercase(boolean columnUppercase) {
        return withNamingPolicy(namingPolicy.withColumnUppercase(columnUppercase));
    }

    public JoyaSettings withTableUppercase(boolean tableUppercase) {
        return withNamingPolicy(namingPolicy.withTableUppercase(tableUppercase));
    }

    public JoyaSettings withTableNameResolver(@Nullable TableNameResolver tableNameResolver) {
        return withNamingPolicy(namingPolicy.withTableNameResolver(tableNameResolver));
    }

    public JoyaSettings withQuoteStyle(@Nullable QuoteStyle quoteStyle) {
        return withNamingPolicy(namingPolicy.withQuoteStyle(quoteStyle));
    }

    public Builder toBuilder() {
        return new Builder(this);
    }

    public static Builder builder() {
        return new Builder();
    }

    public static final class Builder {
        private int queryTimeoutSeconds = 0;
        private int batchSize = DEFAULT_BATCH_SIZE;
        private int maxInClauseSize = DEFAULT_MAX_IN_CLAUSE_SIZE;
        private int maxJoinTable = DEFAULT_MAX_JOIN_TABLE;
        private boolean columnUppercase = false;
        private boolean tableUppercase = false;
        private TableNameResolver tableNameResolver = TableNameResolver.IDENTITY;
        private QuoteStyle quoteStyle = QuoteStyle.NONE;

        private Builder() {
        }

        private Builder(JoyaSettings settings) {
            Objects.requireNonNull(settings, "settings must not be null");
            this.queryTimeoutSeconds = settings.queryTimeoutSeconds();
            this.batchSize = settings.batchSize();
            this.maxInClauseSize = settings.maxInClauseSize();
            this.maxJoinTable = settings.maxJoinTable();
            this.columnUppercase = settings.namingPolicy().columnUppercase();
            this.tableUppercase = settings.namingPolicy().tableUppercase();
            this.tableNameResolver = settings.namingPolicy().tableNameResolver();
            this.quoteStyle = settings.namingPolicy().quoteStyle();
        }

        public Builder queryTimeoutSeconds(int queryTimeoutSeconds) {
            this.queryTimeoutSeconds = queryTimeoutSeconds;
            return this;
        }

        /**
         * 设置默认查询超时（{@code null} 或 {@link Duration#ZERO} 表示不限制；正值按秒向上取整，至少 1 秒；负值抛异常）。
         */
        public Builder queryTimeout(@Nullable Duration queryTimeout) {
            this.queryTimeoutSeconds = toTimeoutSeconds(queryTimeout);
            return this;
        }

        public Builder batchSize(int batchSize) {
            this.batchSize = batchSize;
            return this;
        }

        public Builder maxInClauseSize(int maxInClauseSize) {
            this.maxInClauseSize = maxInClauseSize;
            return this;
        }

        public Builder maxJoinTable(int maxJoinTable) {
            this.maxJoinTable = maxJoinTable;
            return this;
        }

        public Builder columnUppercase(boolean columnUppercase) {
            this.columnUppercase = columnUppercase;
            return this;
        }

        public Builder tableUppercase(boolean tableUppercase) {
            this.tableUppercase = tableUppercase;
            return this;
        }

        /** 动态表名解析策略（按月分表 / schema 切换 / 租户表名）。 */
        public Builder tableNameResolver(@Nullable TableNameResolver tableNameResolver) {
            this.tableNameResolver = Objects.requireNonNullElse(tableNameResolver, TableNameResolver.IDENTITY);
            return this;
        }

        /** 标识符转义风格（反引号 / 双引号 / 方括号）。 */
        public Builder quoteStyle(@Nullable QuoteStyle quoteStyle) {
            this.quoteStyle = Objects.requireNonNullElse(quoteStyle, QuoteStyle.NONE);
            return this;
        }

        public Builder namingPolicy(@Nullable NamingPolicy namingPolicy) {
            NamingPolicy effective = Objects.requireNonNullElse(namingPolicy, NamingPolicy.DEFAULT);
            this.columnUppercase = effective.columnUppercase();
            this.tableUppercase = effective.tableUppercase();
            this.tableNameResolver = effective.tableNameResolver();
            this.quoteStyle = effective.quoteStyle();
            return this;
        }

        public JoyaSettings build() {
            return new JoyaSettings(
                    queryTimeoutSeconds,
                    batchSize,
                    maxInClauseSize,
                    maxJoinTable,
                    new NamingPolicy(columnUppercase, tableUppercase, tableNameResolver, quoteStyle)
            );
        }
    }

    private static int toTimeoutSeconds(@Nullable Duration timeout) {
        if (timeout == null || timeout.isZero()) {
            return 0;
        }
        if (timeout.isNegative()) {
            throw new IllegalArgumentException("queryTimeout must not be negative: " + timeout);
        }
        long seconds = timeout.getSeconds();
        if (timeout.getNano() > 0 && seconds < Long.MAX_VALUE) {
            seconds++;
        }
        return seconds > Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) Math.max(1L, seconds);
    }
}
