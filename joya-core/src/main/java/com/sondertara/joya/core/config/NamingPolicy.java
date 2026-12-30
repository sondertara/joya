package com.sondertara.joya.core.config;

import org.jspecify.annotations.Nullable;

import java.util.Locale;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * 纯 SQL 标识符命名与表名解析策略（零运行限额字段，零项目内外部包依赖）。
 *
 * <p>遵循“显式注解优先”原则：
 * <ul>
 *   <li>当实体或属性未显式声明 {@code @Table(name)} / {@code @Column(name)}，或显式开启了全局大小写强制转换时，按策略转换。</li>
 *   <li>当属性通过 {@code @Column(name = "OrderNo")} 显式声明了混合大小写名称且未开启全局 {@code columnUppercase} 时，原样保留注解文本。</li>
 *   <li>表名解析（动态分表 / schema 切换）通过 {@link TableNameResolver} 在渲染期一次性完成；标识符转义统一委托 {@link QuoteStyle}。</li>
 * </ul>
 *
 * @param columnUppercase   是否将列名转为大写
 * @param tableUppercase    是否将表名（含 schema）转为大写
 * @param tableNameResolver 物理表名解析策略
 * @param quoteStyle        标识符转义风格
 */
public record NamingPolicy(
        boolean columnUppercase,
        boolean tableUppercase,
        TableNameResolver tableNameResolver,
        QuoteStyle quoteStyle
) {

    private static final Pattern SAFE_UNQUOTED_SEGMENT = Pattern.compile("^[A-Za-z_][A-Za-z0-9_$]*$");

    public static final NamingPolicy DEFAULT =
            new NamingPolicy(false, false, TableNameResolver.IDENTITY, QuoteStyle.NONE);

    public NamingPolicy(boolean columnUppercase, boolean tableUppercase) {
        this(columnUppercase, tableUppercase, TableNameResolver.IDENTITY, QuoteStyle.NONE);
    }

    public NamingPolicy(boolean columnUppercase, boolean tableUppercase, TableNameResolver tableNameResolver) {
        this(columnUppercase, tableUppercase, tableNameResolver, QuoteStyle.NONE);
    }

    public NamingPolicy {
        tableNameResolver = Objects.requireNonNullElse(tableNameResolver, TableNameResolver.IDENTITY);
        quoteStyle = Objects.requireNonNullElse(quoteStyle, QuoteStyle.NONE);
    }

    public NamingPolicy withColumnUppercase(boolean newColumnUppercase) {
        return new NamingPolicy(newColumnUppercase, tableUppercase, tableNameResolver, quoteStyle);
    }

    public NamingPolicy withTableUppercase(boolean newTableUppercase) {
        return new NamingPolicy(columnUppercase, newTableUppercase, tableNameResolver, quoteStyle);
    }

    /** 派生新的动态表名解析策略，保留其余命名配置。 */
    public NamingPolicy withTableNameResolver(@Nullable TableNameResolver resolver) {
        return new NamingPolicy(columnUppercase, tableUppercase,
                Objects.requireNonNullElse(resolver, TableNameResolver.IDENTITY), quoteStyle);
    }

    /** 派生新的标识符转义风格，保留其余命名配置。 */
    public NamingPolicy withQuoteStyle(@Nullable QuoteStyle newQuoteStyle) {
        return new NamingPolicy(columnUppercase, tableUppercase, tableNameResolver,
                Objects.requireNonNullElse(newQuoteStyle, QuoteStyle.NONE));
    }

    public @Nullable String formatTable(@Nullable String tableName) {
        if (tableName == null) {
            return null;
        }
        return tableUppercase ? tableName.toUpperCase(Locale.ROOT) : tableName;
    }

    public @Nullable String formatColumn(@Nullable String columnName) {
        if (columnName == null) {
            return null;
        }
        String cased = columnUppercase ? columnName.toUpperCase(Locale.ROOT) : columnName;
        return quoteStyle.quote(cased);
    }

    /**
     * 解析最终写入 SQL 的表名：先按大小写策略格式化，再交给 {@link TableNameResolver}，最后按 {@link QuoteStyle} 转义。
     *
     * @param schema 原始 schema 名，可能为 {@code null}
     * @param table  原始表名（不含 schema）
     */
    public String resolveTable(@Nullable String schema, String table) {
        Objects.requireNonNull(table, "table name must not be null");
        String formattedSchema = schema == null || schema.isBlank() ? null : formatTable(schema);
        String resolved = validateResolvedTable(tableNameResolver.resolve(formattedSchema, formatTable(table)));
        return Objects.requireNonNull(quoteStyle.quote(resolved));
    }

    public @Nullable String quoteIdentifier(@Nullable String identifier) {
        return quoteStyle.quote(identifier);
    }

    private static String validateResolvedTable(String resolved) {
        if (resolved == null || resolved.isBlank()) {
            throw new IllegalArgumentException("TableNameResolver must return a non-blank table name");
        }
        String trimmed = resolved.trim();
        if (trimmed.startsWith(".") || trimmed.endsWith(".") || trimmed.contains("..")) {
            throw new IllegalArgumentException(
                    "Invalid physical table name returned by TableNameResolver: '" + resolved + "'");
        }
        String[] segments = trimmed.split("\\.");
        for (String rawSegment : segments) {
            String segment = rawSegment.trim();
            if (!isSafeTableSegment(segment)) {
                throw new IllegalArgumentException(
                        "Invalid physical table name returned by TableNameResolver: '" + resolved
                                + "'. Only standard SQL identifiers (optionally schema-qualified) are allowed.");
            }
        }
        return trimmed;
    }

    private static boolean isSafeTableSegment(String segment) {
        if (segment.isEmpty()) {
            return false;
        }
        if (SAFE_UNQUOTED_SEGMENT.matcher(segment).matches()) {
            return true;
        }
        return QuoteStyle.DOUBLE_QUOTE.isProperlyQuoted(segment)
                || QuoteStyle.BACKTICK.isProperlyQuoted(segment)
                || QuoteStyle.BRACKET.isProperlyQuoted(segment);
    }
}
