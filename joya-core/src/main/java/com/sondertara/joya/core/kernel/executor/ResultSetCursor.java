package com.sondertara.joya.core.kernel.executor;

import com.sondertara.joya.exceptions.DbException;
import org.jspecify.annotations.Nullable;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Function;

/**
 * 基于 JDBC {@link ResultSet} 的单向 Pull 游标实现：
 * 支持事务所有者线程守卫、首次行惰性绑定 {@link RowMapper#forResultSet(ResultSet)}，
 * 并通过幂等 {@link #close()} 统一归还底层 JDBC 资源。
 *
 * @param <T> 行映射目标类型
 */
public final class ResultSetCursor<T> implements RowCursor<T> {

    private final ResultSet rs;
    private final RowMapper<T> rowMapper;
    private final @Nullable Runnable accessCheck;
    private final Function<SQLException, ? extends RuntimeException> exceptionTranslator;
    private final @Nullable Runnable closeAction;
    private final AtomicBoolean closed = new AtomicBoolean();
    private @Nullable RowMapper<T> boundMapper;
    private @Nullable T current;

    public ResultSetCursor(ResultSet rs, RowMapper<T> rowMapper) {
        this(rs, rowMapper, null, DbException::new, null);
    }

    public ResultSetCursor(ResultSet rs,
                           RowMapper<T> rowMapper,
                           @Nullable Runnable accessCheck,
                           @Nullable Function<SQLException, ? extends RuntimeException> exceptionTranslator,
                           @Nullable Runnable closeAction) {
        this.rs = Objects.requireNonNull(rs, "rs must not be null");
        this.rowMapper = Objects.requireNonNull(rowMapper, "rowMapper must not be null");
        this.accessCheck = accessCheck;
        this.exceptionTranslator = exceptionTranslator == null ? DbException::new : exceptionTranslator;
        this.closeAction = closeAction;
    }

    @Override
    public boolean advance() {
        if (accessCheck != null) {
            accessCheck.run();
        }
        try {
            if (rs.next()) {
                if (boundMapper == null) {
                    boundMapper = rowMapper.forResultSet(rs);
                }
                current = boundMapper.map(rs);
                return true;
            }
            current = null;
            return false;
        } catch (SQLException ex) {
            current = null;
            throw exceptionTranslator.apply(ex);
        } catch (Throwable t) {
            current = null;
            throw t;
        }
    }

    @Override
    public @Nullable T current() {
        return current;
    }

    @Override
    public void close() {
        if (closed.compareAndSet(false, true) && closeAction != null) {
            closeAction.run();
        }
    }
}
