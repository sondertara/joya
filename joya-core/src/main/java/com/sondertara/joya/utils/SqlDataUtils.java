package com.sondertara.joya.utils;

import com.sondertara.joya.exceptions.DbException;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.Reader;
import java.io.StringWriter;
import java.math.BigDecimal;
import java.sql.Blob;
import java.sql.Clob;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;

/**
 * JDBC 结果集列名解析与类型化列值提取工具（支持按目标类型预绑定 {@link ColumnReader}，消除每行每列的类型分支开销）。
 *
 * @author huangxiaohu
 */
public final class SqlDataUtils {

    private static final Logger log = LoggerFactory.getLogger(SqlDataUtils.class);
    private static final char NULL_CHAR = '\u0000';

    /**
     * 针对特定 Java 目标类型预绑定的列值读取器。
     */
    @FunctionalInterface
    public interface ColumnReader {
        @Nullable
        Object read(ResultSet rs, int index, @Nullable String columnClassName) throws SQLException;
    }

    private static final ColumnReader UNTYPED_READER = SqlDataUtils::getResultSetValue;

    private static final ClassValue<ColumnReader> READER_CACHE = new ClassValue<>() {
        @Override
        protected ColumnReader computeValue(Class<?> requiredType) {
            return buildReader(requiredType);
        }
    };

    private SqlDataUtils() {
    }

    /**
     * 获取指定目标类型的预绑定列读取器（基于 {@link ClassValue} 全局无锁缓存）。
     */
    public static ColumnReader readerFor(@Nullable Class<?> requiredType) {
        return requiredType == null ? UNTYPED_READER : READER_CACHE.get(requiredType);
    }

    public static String lookupColumnName(ResultSetMetaData resultSetMetaData, int columnIndex) throws SQLException {
        String name = resultSetMetaData.getColumnLabel(columnIndex);
        if (!Strings.hasLength(name)) {
            name = resultSetMetaData.getColumnName(columnIndex);
        }
        return name;
    }

    public static @Nullable String safeGetColumnClassName(ResultSetMetaData metaData, int columnIndex) {
        try {
            return metaData.getColumnClassName(columnIndex);
        } catch (SQLException | RuntimeException | AbstractMethodError ignored) {
            return null;
        }
    }

    private static String checkNullString(String source) {
        if (null == source) {
            return null;
        }
        if (source.length() == 1 && source.charAt(0) == NULL_CHAR) {
            return null;
        }
        return source;
    }

    private static String readReaderAsString(Reader reader) {
        if (reader == null) {
            return null;
        }
        try (Reader r = reader; StringWriter writer = new StringWriter()) {
            r.transferTo(writer);
            return checkNullString(writer.toString());
        } catch (IOException e) {
            throw new DbException("Failed to read character stream from ResultSet", e);
        }
    }

    private static String readClobAsString(Clob clob) throws SQLException {
        if (clob == null) {
            return null;
        }
        try {
            return readReaderAsString(clob.getCharacterStream());
        } finally {
            freeQuietly(clob);
        }
    }

    private static byte[] readBlobAsBytes(Blob blob) throws SQLException {
        if (blob == null) {
            return null;
        }
        try {
            long length = blob.length();
            if (length == 0L) {
                return new byte[0];
            }
            if (length > Integer.MAX_VALUE) {
                throw new DbException("Blob length [" + length + "] exceeds Integer.MAX_VALUE");
            }
            return blob.getBytes(1L, (int) length);
        } finally {
            freeQuietly(blob);
        }
    }

    private static void freeQuietly(Blob blob) {
        try {
            blob.free();
        } catch (SQLException | RuntimeException | AbstractMethodError ignored) {
            // 部分驱动在只读或自动释放模式下不支持显式 free()
        }
    }

    private static void freeQuietly(Clob clob) {
        try {
            clob.free();
        } catch (SQLException | RuntimeException | AbstractMethodError ignored) {
            // 部分驱动在只读或自动释放模式下不支持显式 free()
        }
    }

    public static Object getResultSetValue(ResultSet rs, int index, @Nullable Class<?> requiredType) throws SQLException {
        return readerFor(requiredType).read(rs, index, null);
    }

    private static ColumnReader buildReader(Class<?> requiredType) {
        if (String.class == requiredType) {
            return (rs, index, colClass) -> checkNullString(rs.getString(index));
        }
        if (boolean.class == requiredType || Boolean.class == requiredType) {
            return (rs, index, colClass) -> {
                boolean v = rs.getBoolean(index);
                return rs.wasNull() ? null : v;
            };
        }
        if (byte.class == requiredType || Byte.class == requiredType) {
            return (rs, index, colClass) -> {
                byte v = rs.getByte(index);
                return rs.wasNull() ? null : v;
            };
        }
        if (short.class == requiredType || Short.class == requiredType) {
            return (rs, index, colClass) -> {
                short v = rs.getShort(index);
                return rs.wasNull() ? null : v;
            };
        }
        if (int.class == requiredType || Integer.class == requiredType) {
            return (rs, index, colClass) -> {
                int v = rs.getInt(index);
                return rs.wasNull() ? null : v;
            };
        }
        if (long.class == requiredType || Long.class == requiredType) {
            return (rs, index, colClass) -> {
                long v = rs.getLong(index);
                return rs.wasNull() ? null : v;
            };
        }
        if (float.class == requiredType || Float.class == requiredType) {
            return (rs, index, colClass) -> {
                float v = rs.getFloat(index);
                return rs.wasNull() ? null : v;
            };
        }
        if (double.class == requiredType || Double.class == requiredType) {
            return (rs, index, colClass) -> {
                double v = rs.getDouble(index);
                return rs.wasNull() ? null : v;
            };
        }
        if (Number.class == requiredType) {
            return (rs, index, colClass) -> {
                Object raw = rs.getObject(index);
                if (raw == null) {
                    return null;
                }
                if (raw instanceof Number num) {
                    return num;
                }
                return rs.getBigDecimal(index);
            };
        }
        if (BigDecimal.class == requiredType) {
            return (rs, index, colClass) -> rs.getBigDecimal(index);
        }
        if (LocalTime.class == requiredType) {
            return (rs, index, colClass) -> readLocalTime(rs, index);
        }
        if (java.sql.Date.class == requiredType) {
            return (rs, index, colClass) -> rs.getDate(index);
        }
        if (java.sql.Time.class == requiredType) {
            return (rs, index, colClass) -> rs.getTime(index);
        }
        if (java.sql.Timestamp.class == requiredType || java.util.Date.class == requiredType) {
            return (rs, index, colClass) -> rs.getTimestamp(index);
        }
        if (java.time.Instant.class == requiredType) {
            return (rs, index, colClass) -> {
                java.sql.Timestamp ts = rs.getTimestamp(index);
                return ts == null ? null : ts.toInstant();
            };
        }
        if (byte[].class == requiredType) {
            return (rs, index, colClass) -> rs.getBytes(index);
        }
        if (Blob.class == requiredType) {
            return (rs, index, colClass) -> rs.getBlob(index);
        }
        if (Clob.class == requiredType) {
            return (rs, index, colClass) -> rs.getClob(index);
        }
        if (requiredType.isEnum()) {
            final Object[] constants = requiredType.getEnumConstants();
            return (rs, index, colClass) -> readEnum(rs, index, requiredType, constants);
        }
        final boolean isLocalDate = LocalDate.class.isAssignableFrom(requiredType);
        final boolean isLocalDateTime = LocalDateTime.class == requiredType;
        final boolean isOffsetDateTime = OffsetDateTime.class.isAssignableFrom(requiredType);
        return (rs, index, colClass) -> readComplexType(
                rs, index, requiredType, colClass, isLocalDate, isLocalDateTime, isOffsetDateTime);
    }

    private static Object readEnum(ResultSet rs, int index, Class<?> requiredType, Object[] constants) throws SQLException {
        Object obj = rs.getObject(index);
        if (obj == null) {
            return null;
        }
        if (requiredType.isInstance(obj)) {
            return obj;
        }
        if (obj instanceof Number num) {
            int ordinal = num.intValue();
            if (constants != null && ordinal >= 0 && ordinal < constants.length) {
                return constants[ordinal];
            }
            return ConvertUtils.convert(ordinal, requiredType);
        }
        String text = (obj instanceof String s) ? s : rs.getString(index);
        if (text == null) {
            return null;
        }
        if (constants != null) {
            for (Object constant : constants) {
                Enum<?> e = (Enum<?>) constant;
                if (e.name().equals(text) || e.name().equalsIgnoreCase(text)) {
                    return e;
                }
            }
        }
        return ConvertUtils.convert(text, requiredType);
    }

    private static Object readComplexType(
            ResultSet rs,
            int index,
            Class<?> requiredType,
            @Nullable String cachedColumnClassName,
            boolean isLocalDate,
            boolean isLocalDateTime,
            boolean isOffsetDateTime
    ) throws SQLException {
        String columnClassName = cachedColumnClassName != null
                ? cachedColumnClassName
                : safeGetColumnClassName(rs.getMetaData(), index);
        try {
            if (isLocalDate) {
                if (String.class.getName().equals(columnClassName)) {
                    return ConvertUtils.convert(rs.getObject(index), requiredType);
                } else {
                    java.sql.Date d = rs.getDate(index);
                    return d == null ? null : d.toLocalDate();
                }
            } else if (isLocalDateTime) {
                if (String.class.getName().equals(columnClassName)) {
                    return ConvertUtils.convert(rs.getObject(index), requiredType);
                } else {
                    java.sql.Timestamp ts = rs.getTimestamp(index);
                    return ts == null ? null : ts.toLocalDateTime();
                }
            } else if (isOffsetDateTime) {
                if (String.class.getName().equals(columnClassName)) {
                    return ConvertUtils.convert(rs.getObject(index), requiredType);
                }
                OffsetDateTime stored = readStoredOffsetDateTime(rs, index);
                if (stored != null) {
                    return stored;
                }
                java.sql.Timestamp ts = rs.getTimestamp(index);
                return ts == null ? null : ts.toLocalDateTime().atZone(ZoneId.systemDefault()).toOffsetDateTime();
            }
        } catch (Exception e) {
            if (log.isDebugEnabled()) {
                log.debug("Column of type {} cannot be converted to {}", columnClassName, requiredType.getName(), e);
            }
        }
        try {
            return ConvertUtils.convert(rs.getObject(index), requiredType);
        } catch (Exception e) {
            if (log.isDebugEnabled()) {
                log.debug("Column of type {} cannot be converted to {} by ConvertUtils", columnClassName, requiredType.getName(), e);
            }
        }
        try {
            return rs.getObject(index, requiredType);
        } catch (AbstractMethodError err) {
            log.debug("JDBC driver does not implement JDBC 4.1 'getObject(int, Class)' method", err);
        } catch (SQLFeatureNotSupportedException ex) {
            log.debug("JDBC driver does not support JDBC 4.1 'getObject(int, Class)' method", ex);
        } catch (SQLException ex) {
            log.debug("JDBC driver has limited support for JDBC 4.1 'getObject(int, Class)' method", ex);
        }

        return getResultSetValue(rs, index, columnClassName);
    }

    /**
     * 优先按 JDBC 4.2 的 {@link OffsetDateTime} 直读，保留数据库列内的原始时区偏移。
     *
     * <p>部分驱动不支持该类型转换（或仅返回通用对象），此时返回 {@code null} 交由调用方回退到
     * {@link java.sql.Timestamp}；该回退路径只能以 JVM 默认时区表示，原始偏移不可恢复。
     */
    private static @Nullable OffsetDateTime readStoredOffsetDateTime(ResultSet rs, int index) throws SQLException {
        try {
            OffsetDateTime value = rs.getObject(index, OffsetDateTime.class);
            if (value != null) {
                return value;
            }
            if (rs.wasNull()) {
                return null;
            }
        } catch (SQLException | RuntimeException | AbstractMethodError ignored) {
            // 驱动不支持 OffsetDateTime 直读，继续尝试通用对象与字符串
        }
        Object raw = rs.getObject(index);
        if (raw == null) {
            return null;
        }
        if (raw instanceof OffsetDateTime odt) {
            return odt;
        }
        if (raw instanceof String text) {
            return ConvertUtils.convert(text, OffsetDateTime.class);
        }
        return null;
    }

    private static LocalTime readLocalTime(ResultSet rs, int index) throws SQLException {
        Throwable failure = null;
        try {
            return rs.getObject(index, LocalTime.class);
        } catch (SQLException | RuntimeException | AbstractMethodError e) {
            failure = e;
        }

        Object raw = null;
        boolean rawAvailable = false;
        try {
            raw = rs.getObject(index);
            rawAvailable = true;
        } catch (SQLException | RuntimeException | AbstractMethodError e) {
            failure = e;
        }
        if (rawAvailable && raw == null) {
            return null;
        }
        if (raw != null && !(raw instanceof java.sql.Time)) {
            try {
                return ConvertUtils.convert(raw, LocalTime.class);
            } catch (RuntimeException e) {
                failure = e;
            }
        }
        if (raw instanceof java.sql.Time time) {
            LocalTime rawTime = ConvertUtils.convert(time, LocalTime.class);
            if (rawTime.getNano() != 0) {
                return rawTime;
            }
        }

        // 无法从 java.sql.Time 确认小数秒时，只允许继续尝试无损字符串。
        try {
            String text = rs.getString(index);
            if (text != null) {
                return ConvertUtils.convert(text, LocalTime.class);
            }
            if (raw == null) {
                return null;
            }
        } catch (SQLException | RuntimeException e) {
            failure = e;
        }
        throw new DbException(
                "Cannot read column " + index + " as LocalTime without losing fractional seconds", failure);
    }

    public static Object getResultSetValue(ResultSet rs, int index, @Nullable String cachedColumnClassName) throws SQLException {
        Object obj = rs.getObject(index);
        if (null == obj) {
            return null;
        }
        String className = obj.getClass().getName();

        if (obj instanceof String s) {
            return checkNullString(s);
        } else if (obj instanceof Blob blob) {
            obj = readBlobAsBytes(blob);
        } else if (obj instanceof Clob clob) {
            obj = readClobAsString(clob);
        } else if ("oracle.sql.TIMESTAMP".equals(className) || "oracle.sql.TIMESTAMPTZ".equals(className)) {
            obj = rs.getTimestamp(index);
        } else if (className.startsWith("oracle.sql.DATE")) {
            String metaDataClassName = cachedColumnClassName != null
                    ? cachedColumnClassName
                    : safeGetColumnClassName(rs.getMetaData(), index);
            if ("java.sql.Timestamp".equals(metaDataClassName) || "oracle.sql.TIMESTAMP".equals(metaDataClassName)) {
                obj = rs.getTimestamp(index);
            } else {
                obj = rs.getDate(index);
            }
        } else if (obj instanceof java.sql.Date) {
            String metaDataClassName = cachedColumnClassName != null
                    ? cachedColumnClassName
                    : safeGetColumnClassName(rs.getMetaData(), index);
            if ("java.sql.Timestamp".equals(metaDataClassName)) {
                obj = rs.getTimestamp(index);
            }
        } else if (obj instanceof Reader reader) {
            obj = readReaderAsString(reader);
        }
        return obj;
    }
}
