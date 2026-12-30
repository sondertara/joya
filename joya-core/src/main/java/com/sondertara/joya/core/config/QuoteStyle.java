package com.sondertara.joya.core.config;

import org.jspecify.annotations.Nullable;

import java.util.StringJoiner;

/**
 * 数据库标识符（表名、列名、Schema 名）引用转义风格。
 */
public enum QuoteStyle {

    /** 反引号风格（MySQL / MariaDB / TiDB / ClickHouse / GBase）。 */
    BACKTICK('`', '`'),

    /** ANSI 双引号风格（PostgreSQL / Oracle / H2 / SQLite / DB2 / 达梦 / 金仓 / GaussDB）。 */
    DOUBLE_QUOTE('"', '"'),

    /** 方括号风格（SQL Server / Sybase）。 */
    BRACKET('[', ']'),

    /** 不转义。 */
    NONE('\0', '\0');

    private final char openQuote;
    private final char closeQuote;

    QuoteStyle(char openQuote, char closeQuote) {
        this.openQuote = openQuote;
        this.closeQuote = closeQuote;
    }

    public char openQuote() {
        return openQuote;
    }

    public char closeQuote() {
        return closeQuote;
    }

    /**
     * 对标识符（支持 {@code schema.table} 点号分隔形式）进行安全转义。
     */
    public @Nullable String quote(@Nullable String identifier) {
        if (identifier == null || identifier.isBlank() || this == NONE || "*".equals(identifier.trim())) {
            return identifier;
        }
        String trimmed = identifier.trim();
        if (trimmed.indexOf('.') > 0) {
            String[] parts = trimmed.split("\\.");
            StringJoiner joiner = new StringJoiner(".");
            for (String part : parts) {
                joiner.add(quoteSingle(part.trim()));
            }
            return joiner.toString();
        }
        return quoteSingle(trimmed);
    }

    private String quoteSingle(String part) {
        if (part.isEmpty() || "*".equals(part)) {
            return part;
        }
        if (isProperlyQuoted(part)) {
            return part;
        }
        String closeStr = String.valueOf(closeQuote);
        String escaped = part.replace(closeStr, closeStr + closeStr);
        return openQuote + escaped + closeQuote;
    }

    /** 判断单个标识符段是否已按当前转义风格合法闭合包裹（供同包 {@link NamingPolicy} 共用）。 */
    boolean isProperlyQuoted(String segment) {
        if (this == NONE || segment == null || segment.length() < 2) {
            return false;
        }
        if (segment.charAt(0) != openQuote || segment.charAt(segment.length() - 1) != closeQuote) {
            return false;
        }
        int end = segment.length() - 1;
        for (int i = 1; i < end; i++) {
            char c = segment.charAt(i);
            if (c == closeQuote) {
                if (i + 1 < end && segment.charAt(i + 1) == closeQuote) {
                    i++;
                } else {
                    return false;
                }
            } else if (openQuote != closeQuote && c == openQuote) {
                return false;
            }
        }
        return true;
    }
}
