package com.sondertara.joya.core.kernel.statement;

import com.sondertara.joya.core.config.JoyaSettings;
import com.sondertara.joya.core.config.NamingPolicy;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * 统一单趟流式 SQL 渲染器 —— 全仓唯一把 {@link SqlNode} 结构树编译为物理 SQL 与参数/批槽位的组件。
 *
 * <p>核心特性：
 * <ul>
 *   <li><b>单 {@link StringBuilder} 直写</b>：消除逐子句、逐列的临时字符串与集合拷贝；</li>
 *   <li><b>渲染期统一格式化与限额执法</b>：列标识符在此处按 {@link NamingPolicy} 统一施加大小写与引号转义，
 *       使 {@code SqlRewriter} 新增的列自动继承客户端命名策略；{@link SqlNode.In} 亦在此按
 *       {@link JoyaSettings#maxInClauseSize()} 执行单趟上限校验或德摩根律流式分片；</li>
 *   <li><b>单条与批量同源单趟编译</b>：在遍历 AST 的同时完成参数收集或 {@link BatchSlot} 槽位编译，
 *       仅对显式 {@link SqlNode.Raw} 片段校验占位符计数，纯 AST 节点零二次词法扫描。</li>
 * </ul>
 */
public final class SqlRenderer {

    private SqlRenderer() {
    }

    /** 按默认配置把 AST 编译为不可变 {@link SqlStatement}。 */
    public static SqlStatement render(SqlNode node, StatementMetadata metadata) {
        return render(node, metadata, JoyaSettings.DEFAULT);
    }

    /** 按指定运行配置把 AST 编译为不可变 {@link SqlStatement}。 */
    public static SqlStatement render(SqlNode node, StatementMetadata metadata, @Nullable JoyaSettings settings) {
        Objects.requireNonNull(node, "node must not be null");
        StatementMetadata effectiveMeta = metadata == null ? StatementMetadata.empty() : metadata;
        JoyaSettings effectiveSettings = settings == null ? JoyaSettings.DEFAULT : settings;
        DbType dbType = effectiveMeta.dbType();
        StringBuilder sql = new StringBuilder(128);
        SingleParamSink sink = new SingleParamSink(dbType);
        renderNode(node, sql, sink, effectiveSettings, dbType);
        return SqlStatement.of(sql.toString(), sink.toList(), effectiveMeta);
    }

    /** 按指定运行配置把 {@link AstStatement} 编译为不可变 {@link SqlStatement}。 */
    public static SqlStatement render(AstStatement statement, @Nullable JoyaSettings settings) {
        Objects.requireNonNull(statement, "statement must not be null");
        return render(statement.ast(), statement.metadata(), settings);
    }

    /** 按指定运行配置把 {@link BatchAstStatement} 单趟编译为不可变物理 {@link BatchSqlStatement}。 */
    public static BatchSqlStatement render(BatchAstStatement batch, @Nullable JoyaSettings settings) {
        Objects.requireNonNull(batch, "batch must not be null");
        JoyaSettings effectiveSettings = settings == null ? JoyaSettings.DEFAULT : settings;
        DbType dbType = batch.metadata().dbType();
        StringBuilder sql = new StringBuilder(128);
        BatchSlotSink sink = new BatchSlotSink(batch.columns(), dbType);
        renderNode(batch.ast(), sql, sink, effectiveSettings, dbType);
        List<BatchSlot> slots = sink.finish();
        return new BatchSqlStatement(
                sql.toString(),
                batch.columns(),
                batch.rows(),
                batch.metadata(),
                batch.batchSize(),
                batch.returnGeneratedKeys(),
                slots);
    }

    private interface ParamSink {
        void onParam(String name, SqlNode.Param.Binding binding, ParameterSource source);

        void onRaw(SqlNode.Raw raw);
    }

    private static final class SingleParamSink implements ParamSink {
        private final @Nullable DbType dbType;
        private List<SqlParameter> params;

        SingleParamSink(@Nullable DbType dbType) {
            this.dbType = dbType;
        }

        @Override
        public void onParam(String name, SqlNode.Param.Binding binding, ParameterSource source) {
            if (binding instanceof SqlNode.Param.RowSlot slot) {
                throw new IllegalStateException(
                        "Batch template parameter RowSlot(" + slot.rowIndex()
                                + ") must not appear in a single-row SqlStatement");
            }
            Object value = ((SqlNode.Param.Bound) binding).value();
            if (params == null) {
                params = new ArrayList<>(8);
            }
            int idx = params.size() + 1;
            String effectiveName = (name == null || name.isBlank()) ? "p" + idx : name;
            params.add(SqlParameter.of(idx, effectiveName, value, source));
        }

        @Override
        public void onRaw(SqlNode.Raw raw) {
            validateRawPlaceholders(raw, dbType);
            List<SqlParameter> rawParams = raw.parameters();
            if (rawParams.isEmpty()) {
                return;
            }
            if (params == null) {
                params = new ArrayList<>(Math.max(8, rawParams.size()));
            }
            for (SqlParameter p : rawParams) {
                int idx = params.size() + 1;
                params.add(SqlParameter.of(idx, p.name(), p.value(), p.source(), p.binder()));
            }
        }

        List<SqlParameter> toList() {
            return params == null ? List.of() : List.copyOf(params);
        }
    }

    private static final class BatchSlotSink implements ParamSink {
        private final List<ColumnBinding> columns;
        private final boolean[] seenRow;
        private final @Nullable DbType dbType;
        private final List<BatchSlot> slots;
        private int seenCount;

        BatchSlotSink(List<ColumnBinding> columns, @Nullable DbType dbType) {
            this.columns = columns;
            this.seenRow = new boolean[columns.size()];
            this.dbType = dbType;
            this.slots = new ArrayList<>(columns.size() + 2);
        }

        @Override
        public void onParam(String name, SqlNode.Param.Binding binding, ParameterSource source) {
            if (binding instanceof SqlNode.Param.RowSlot slot) {
                int idx = slot.rowIndex();
                int baseCount = columns.size();
                if (idx < 0 || idx >= baseCount) {
                    throw new IllegalStateException(
                            "Batch template referenced out-of-bounds row column index " + idx
                                    + " (column count=" + baseCount + ")");
                }
                if (seenRow[idx]) {
                    throw new IllegalStateException(
                            "Batch template must not duplicate base row parameter '"
                                    + columns.get(idx).name() + "'");
                }
                seenRow[idx] = true;
                seenCount++;
                slots.add(new BatchSlot.Row(idx, columns.get(idx), source));
            } else {
                Object value = ((SqlNode.Param.Bound) binding).value();
                appendConstSlot(name, value, source, null);
            }
        }

        @Override
        public void onRaw(SqlNode.Raw raw) {
            validateRawPlaceholders(raw, dbType);
            for (SqlParameter p : raw.parameters()) {
                appendConstSlot(p.name(), p.value(), p.source(), p.binder());
            }
        }

        private void appendConstSlot(String name, @Nullable Object value, ParameterSource source,
                                     @Nullable ParameterBinder binder) {
            String effectiveName = (name == null || name.isBlank()) ? "const_" + (slots.size() + 1) : name;
            slots.add(new BatchSlot.Const(effectiveName, value, source,
                    Objects.requireNonNullElse(binder, ParameterBinder.DEFAULT)));
        }

        List<BatchSlot> finish() {
            int baseCount = columns.size();
            if (seenCount != baseCount) {
                for (int i = 0; i < baseCount; i++) {
                    if (!seenRow[i]) {
                        throw new IllegalStateException(
                                "Batch template missing base row parameter '"
                                        + columns.get(i).name() + "' at index " + i);
                    }
                }
            }
            return List.copyOf(slots);
        }
    }

    private static void validateRawPlaceholders(SqlNode.Raw raw, @Nullable DbType dbType) {
        int placeholders = SqlFormatUtils.countPlaceholders(raw.sql(), dbType);
        int provided = raw.parameters().size();
        if (placeholders != provided) {
            throw new IllegalArgumentException(
                    "SQL placeholder count (" + placeholders + ") does not match parameter count ("
                            + provided + ") in Raw node: " + raw.sql());
        }
    }

    private static String formatColumn(String columnName, NamingPolicy policy) {
        if ("*".equals(columnName)) {
            return "*";
        }
        return Objects.requireNonNullElse(policy.formatColumn(columnName), columnName);
    }

    private static void renderNode(SqlNode node, StringBuilder sql, ParamSink sink,
                                   JoyaSettings settings, @Nullable DbType dbType) {
        NamingPolicy policy = settings.namingPolicy();
        if (node instanceof SqlNode.Raw raw) {
            sql.append(raw.sql());
            sink.onRaw(raw);
            return;
        }
        if (node instanceof SqlNode.Table table) {
            sql.append(table.physicalName());
            if (!table.alias().isBlank()) {
                sql.append(' ').append(table.alias());
            }
            return;
        }
        if (node instanceof SqlNode.Column column) {
            if (column.table() != null && !column.table().alias().isBlank()) {
                sql.append(column.table().alias()).append('.');
            }
            sql.append(formatColumn(column.name(), policy));
            return;
        }
        if (node instanceof SqlNode.Param param) {
            sql.append('?');
            sink.onParam(param.name(), param.binding(), param.source());
            return;
        }
        if (node instanceof SqlNode.Func func) {
            sql.append(func.name()).append('(');
            if (func.star()) {
                sql.append('*');
            } else {
                if (func.distinct()) {
                    sql.append("DISTINCT ");
                }
                renderSeparated(func.args(), sql, sink, settings, dbType);
            }
            sql.append(')');
            return;
        }
        if (node instanceof SqlNode.Binary binary) {
            renderOperand(binary.left(), binary.op(), false, sql, sink, settings, dbType);
            sql.append(' ').append(binary.op().symbol()).append(' ');
            renderOperand(binary.right(), binary.op(), true, sql, sink, settings, dbType);
            return;
        }
        if (node instanceof SqlNode.Between between) {
            renderNode(between.value(), sql, sink, settings, dbType);
            sql.append(between.negated() ? " NOT BETWEEN " : " BETWEEN ");
            renderNode(between.lower(), sql, sink, settings, dbType);
            sql.append(" AND ");
            renderNode(between.upper(), sql, sink, settings, dbType);
            return;
        }
        if (node instanceof SqlNode.In in) {
            renderInNode(in, sql, sink, settings, dbType);
            return;
        }
        if (node instanceof SqlNode.Unary unary) {
            renderNode(unary.operand(), sql, sink, settings, dbType);
            sql.append(' ').append(unary.op().sql());
            return;
        }
        if (node instanceof SqlNode.Like like) {
            renderNode(like.value(), sql, sink, settings, dbType);
            sql.append(like.negated() ? " NOT LIKE " : " LIKE ");
            renderNode(like.pattern(), sql, sink, settings, dbType);
            if (like.escaped()) {
                sql.append(dbType != null && dbType.isLikeMysql() ? " ESCAPE '\\\\'" : " ESCAPE '\\'");
            }
            return;
        }
        if (node instanceof SqlNode.Order order) {
            renderNode(order.expression(), sql, sink, settings, dbType);
            sql.append(' ').append(order.direction().name());
            return;
        }
        if (node instanceof SqlNode.Alias alias) {
            renderNode(alias.expression(), sql, sink, settings, dbType);
            if (!alias.alias().isBlank()) {
                sql.append(" AS ").append(alias.alias());
            }
            return;
        }
        if (node instanceof SqlNode.Group group) {
            sql.append('(');
            renderNode(group.body(), sql, sink, settings, dbType);
            sql.append(')');
            return;
        }
        if (node instanceof SqlNode.Assignment assignment) {
            sql.append(formatColumn(assignment.column(), policy)).append(" = ");
            renderNode(assignment.value(), sql, sink, settings, dbType);
            return;
        }
        if (node instanceof SqlNode.From from) {
            renderNode(from.root(), sql, sink, settings, dbType);
            for (SqlNode.Join join : from.joins()) {
                sql.append(' ').append(join.kind().sql()).append(' ');
                renderNode(join.table(), sql, sink, settings, dbType);
                sql.append(" ON ");
                renderNode(join.on(), sql, sink, settings, dbType);
            }
            return;
        }
        if (node instanceof SqlNode.Join join) {
            sql.append(join.kind().sql()).append(' ');
            renderNode(join.table(), sql, sink, settings, dbType);
            sql.append(" ON ");
            renderNode(join.on(), sql, sink, settings, dbType);
            return;
        }
        if (node instanceof SqlNode.Count count) {
            sql.append("SELECT COUNT(*) FROM (");
            int innerStart = sql.length();
            renderSelectNode(count.select(), false, sql, sink, settings, dbType);
            String alias = SqlFormatUtils.chooseUniqueIdentifier(sql.subSequence(innerStart, sql.length()), "TEMP_T");
            sql.append(") ").append(alias);
            return;
        }
        if (node instanceof SqlNode.Select select) {
            renderSelectNode(select, true, sql, sink, settings, dbType);
            return;
        }
        if (node instanceof SqlNode.Insert insert) {
            renderInsertNode(insert, sql, sink, settings, dbType);
            return;
        }
        if (node instanceof SqlNode.Upsert upsert) {
            renderUpsertNode(upsert, sql, sink, settings, dbType);
            return;
        }
        if (node instanceof SqlNode.Update update) {
            renderUpdateNode(update, sql, sink, settings, dbType);
            return;
        }
        if (node instanceof SqlNode.Delete delete) {
            renderDeleteNode(delete, sql, sink, settings, dbType);
            return;
        }
        if (node instanceof SqlNode.Truncate truncate) {
            sql.append("TRUNCATE TABLE ");
            renderNode(truncate.table(), sql, sink, settings, dbType);
            return;
        }
        throw new IllegalStateException("Unknown SqlNode: " + node.getClass().getName());
    }

    private static void renderInNode(SqlNode.In in, StringBuilder sql, ParamSink sink,
                                     JoyaSettings settings, @Nullable DbType dbType) {
        List<SqlNode> values = in.values();
        int maxInSize = settings.maxInClauseSize();
        if (values.size() <= maxInSize) {
            renderInChunk(in.value(), values, 0, values.size(), in.negated(), sql, sink, settings, dbType);
            return;
        }
        if (!in.chunked()) {
            throw new IllegalArgumentException(
                    "IN clause size (" + values.size() + ") exceeds maxInClauseSize (" + maxInSize
                            + "); use inChunked/notInChunked or increase JoyaSettings.maxInClauseSize");
        }
        // De Morgan 定律：col IN (A∪B) 等价于 (col IN A OR col IN B)；col NOT IN (A∪B) 等价于 (col NOT IN A AND col NOT IN B)
        String connector = in.negated() ? " AND " : " OR ";
        sql.append('(');
        for (int start = 0; start < values.size(); start += maxInSize) {
            if (start > 0) {
                sql.append(connector);
            }
            int end = Math.min(start + maxInSize, values.size());
            renderInChunk(in.value(), values, start, end, in.negated(), sql, sink, settings, dbType);
        }
        sql.append(')');
    }

    private static void renderInChunk(SqlNode target, List<SqlNode> values, int start, int end,
                                      boolean negated, StringBuilder sql, ParamSink sink,
                                      JoyaSettings settings, @Nullable DbType dbType) {
        renderNode(target, sql, sink, settings, dbType);
        sql.append(negated ? " NOT IN (" : " IN (");
        for (int i = start; i < end; i++) {
            if (i > start) {
                sql.append(", ");
            }
            renderNode(values.get(i), sql, sink, settings, dbType);
        }
        sql.append(')');
    }

    private static void renderSeparated(List<SqlNode> nodes, StringBuilder sql, ParamSink sink,
                                        JoyaSettings settings, @Nullable DbType dbType) {
        for (int i = 0; i < nodes.size(); i++) {
            if (i > 0) {
                sql.append(", ");
            }
            renderNode(nodes.get(i), sql, sink, settings, dbType);
        }
    }

    private static void renderOperand(SqlNode operand, SqlNode.BinaryOp parentOp, boolean rightSide,
                                      StringBuilder sql, ParamSink sink,
                                      JoyaSettings settings, @Nullable DbType dbType) {
        boolean wrap = operand instanceof SqlNode.Binary child
                && parentOp.requiresParens(child.op(), rightSide);
        if (wrap) {
            sql.append('(');
        }
        renderNode(operand, sql, sink, settings, dbType);
        if (wrap) {
            sql.append(')');
        }
    }

    private static void renderSelectNode(SqlNode.Select select, boolean includeLock,
                                         StringBuilder sql, ParamSink sink,
                                         JoyaSettings settings, @Nullable DbType dbType) {
        sql.append("SELECT ");
        if (select.distinct()) {
            sql.append("DISTINCT ");
        }
        renderSeparated(select.projections(), sql, sink, settings, dbType);
        sql.append(" FROM ");
        renderNode(select.from(), sql, sink, settings, dbType);
        appendClause(" WHERE ", select.where(), sql, sink, settings, dbType);
        if (!select.groupBy().isEmpty()) {
            sql.append(" GROUP BY ");
            renderSeparated(select.groupBy(), sql, sink, settings, dbType);
        }
        appendClause(" HAVING ", select.having(), sql, sink, settings, dbType);
        if (!select.orderBy().isEmpty()) {
            sql.append(" ORDER BY ");
            renderSeparated(select.orderBy(), sql, sink, settings, dbType);
        }
        if (includeLock) {
            renderLockClause(select.lockMode(), sql, dbType);
        }
    }

    private static void appendClause(String prefix, @Nullable SqlNode clause,
                                     StringBuilder sql, ParamSink sink,
                                     JoyaSettings settings, @Nullable DbType dbType) {
        if (clause == null) {
            return;
        }
        if (clause instanceof SqlNode.Raw raw && raw.sql().isBlank()) {
            return;
        }
        sql.append(prefix);
        renderNode(clause, sql, sink, settings, dbType);
    }

    private static void renderLockClause(LockMode lockMode, StringBuilder sql, @Nullable DbType dbType) {
        if (lockMode == null || lockMode == LockMode.NONE) {
            return;
        }
        if (dbType == DbType.sqlite) {
            throw new UnsupportedOperationException("SQLite does not support SELECT ... FOR UPDATE row-level locking");
        }
        switch (lockMode) {
            case FOR_UPDATE -> sql.append(" FOR UPDATE");
            case FOR_UPDATE_NOWAIT -> sql.append(" FOR UPDATE NOWAIT");
            case FOR_UPDATE_SKIP_LOCKED -> sql.append(" FOR UPDATE SKIP LOCKED");
            default -> {
            }
        }
    }

    private static void renderInsertNode(SqlNode.Insert insert, StringBuilder sql, ParamSink sink,
                                         JoyaSettings settings, @Nullable DbType dbType) {
        NamingPolicy policy = settings.namingPolicy();
        sql.append("INSERT INTO ");
        renderNode(insert.table(), sql, sink, settings, dbType);
        List<String> columns = insert.columns();
        if (columns.isEmpty()) {
            sql.append(" DEFAULT VALUES");
            return;
        }
        sql.append(" (");
        appendFormattedColumns(columns, sql, policy);
        sql.append(") VALUES ");
        renderValues(insert.rows(), sql, sink, settings, dbType);
    }

    private static void appendFormattedColumns(List<String> columns, StringBuilder sql, NamingPolicy policy) {
        for (int i = 0; i < columns.size(); i++) {
            if (i > 0) {
                sql.append(", ");
            }
            sql.append(formatColumn(columns.get(i), policy));
        }
    }

    private static void renderUpsertNode(SqlNode.Upsert upsert, StringBuilder sql, ParamSink sink,
                                         JoyaSettings settings, @Nullable DbType dbType) {
        NamingPolicy policy = settings.namingPolicy();
        SqlNode.Insert insert = upsert.insert();
        String keyCol = formatColumn(upsert.keyColumn(), policy);
        if (upsert.style() == UpsertStyle.MERGE) {
            sql.append("MERGE INTO ");
            renderNode(insert.table(), sql, sink, settings, dbType);
            sql.append(" (");
            appendFormattedColumns(insert.columns(), sql, policy);
            sql.append(") KEY (").append(keyCol).append(") VALUES ");
            renderValues(insert.rows(), sql, sink, settings, dbType);
            return;
        }
        renderInsertNode(insert, sql, sink, settings, dbType);
        List<String> updateColumns = upsert.updateColumns();
        if (upsert.style() == UpsertStyle.ON_CONFLICT) {
            if (updateColumns.isEmpty()) {
                sql.append(" ON CONFLICT (").append(keyCol).append(") DO NOTHING");
                return;
            }
            sql.append(" ON CONFLICT (").append(keyCol).append(") DO UPDATE SET ");
            for (int i = 0; i < updateColumns.size(); i++) {
                if (i > 0) {
                    sql.append(", ");
                }
                String col = formatColumn(updateColumns.get(i), policy);
                sql.append(col).append(" = EXCLUDED.").append(col);
            }
            return;
        }
        if (upsert.style() == UpsertStyle.ON_DUPLICATE_KEY) {
            sql.append(" ON DUPLICATE KEY UPDATE ");
            if (updateColumns.isEmpty()) {
                sql.append(keyCol).append(" = ").append(keyCol);
                return;
            }
            for (int i = 0; i < updateColumns.size(); i++) {
                if (i > 0) {
                    sql.append(", ");
                }
                String col = formatColumn(updateColumns.get(i), policy);
                sql.append(col).append(" = VALUES(").append(col).append(')');
            }
            return;
        }
        throw new IllegalStateException("Unsupported upsert style: " + upsert.style());
    }

    private static void renderValues(List<List<SqlNode>> rows, StringBuilder sql, ParamSink sink,
                                     JoyaSettings settings, @Nullable DbType dbType) {
        for (int rowIndex = 0; rowIndex < rows.size(); rowIndex++) {
            if (rowIndex > 0) {
                sql.append(", ");
            }
            sql.append('(');
            renderSeparated(rows.get(rowIndex), sql, sink, settings, dbType);
            sql.append(')');
        }
    }

    private static void renderUpdateNode(SqlNode.Update update, StringBuilder sql, ParamSink sink,
                                         JoyaSettings settings, @Nullable DbType dbType) {
        sql.append("UPDATE ");
        renderNode(update.table(), sql, sink, settings, dbType);
        sql.append(" SET ");
        List<SqlNode.Assignment> assignments = update.assignments();
        for (int i = 0; i < assignments.size(); i++) {
            if (i > 0) {
                sql.append(", ");
            }
            renderNode(assignments.get(i), sql, sink, settings, dbType);
        }
        appendClause(" WHERE ", update.where(), sql, sink, settings, dbType);
    }

    private static void renderDeleteNode(SqlNode.Delete delete, StringBuilder sql, ParamSink sink,
                                         JoyaSettings settings, @Nullable DbType dbType) {
        sql.append("DELETE FROM ");
        renderNode(delete.table(), sql, sink, settings, dbType);
        appendClause(" WHERE ", delete.where(), sql, sink, settings, dbType);
    }
}
