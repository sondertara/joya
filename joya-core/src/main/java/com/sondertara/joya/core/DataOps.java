package com.sondertara.joya.core;

import com.sondertara.joya.core.config.JoyaSettings;
import com.sondertara.joya.core.kernel.connection.ConnectionCallback;
import com.sondertara.joya.core.kernel.statement.DbType;
import com.sondertara.joya.core.kernel.statement.SqlStatement;
import com.sondertara.joya.core.query.dsl.Query;

import java.io.Reader;
import java.io.StringReader;
import java.util.Objects;
import java.util.function.UnaryOperator;

/**
 * 数据操作入口 —— Joya 统一的数据操作门面：{@code 入口.from(实体)}（统一查询）、{@code 入口.of(实体)}（实体写与按主键读）
 * 或 {@code 入口.sql(...)}（参数化 SQL）再接链式调用。
 *
 * <p>{@link JoyaClient}（自动提交）与 {@link com.sondertara.joya.core.tx.Tx}（事务）都实现本接口，
 * 因此<b>事务内外写法完全一致，区别只在于调用对象</b>。仓储代码可直接接收 {@code DataOps}，
 * 由调用方决定传入自动提交入口还是事务：
 *
 * <pre>{@code
 * void transfer(DataOps db, long from, long to, int amount) {
 *     db.sql("update account set bal = bal - ? where id = ?", amount, from).update();
 *     db.sql("update account set bal = bal + ? where id = ?", amount, to).update();
 * }
 * joya.tx(tx -> transfer(tx, 1, 2, 10));   // 原子
 * }</pre>
 *
 * <p>使用须知（完整速查见类路径资源 {@code META-INF/joya/llms.txt}）：
 * <ul>
 *   <li>条件构建器 {@code WhereCriterion} 默认严格非空，动态跳过空值请显式使用 {@code *IfPresent} / {@code *IfNotBlank} / {@code *IfNotEmpty}；</li>
 *   <li>分页统一为 <b>0-based</b>（{@code PageRequest.of(0, 10)} 为首页）；</li>
 *   <li>流式 {@code of(Entity.class).update()/delete()} 默认禁止全表操作，全表变更须显式调用 {@code allowAll()}；</li>
 *   <li>事务句柄 {@code Tx} 禁止跨线程传递，多线程并发请共享 {@link JoyaClient}。</li>
 * </ul>
 */
public interface DataOps {

    /** 统一查询入口（单表、联表、部分列、DTO/Record 投影、分组聚合、分页全部由此进入）。 */
    <T> Query<T> from(Class<T> entityType);

    /** 将预构建（如离线 {@link Query#of(Class)}）的查询模板绑定到当前数据源/事务上下文执行（不污染原模板）。 */
    <T> Query<T> from(Query<T> query);

    /** 实体域操作入口（实体级写操作、列级变更构建器、按主键快捷读）。 */
    <T> EntityOps<T> of(Class<T> entityType);

    /** 参数化原生 SQL 入口（支持 {@code ?} 位置参数，或不传 {@code args} 时经 {@link SqlOps#bind} / {@link SqlOps#bindMap} / {@link SqlOps#bindBean} 绑定 {@code :name} 具名参数）。 */
    SqlOps sql(String sql, Object... args);

    /** 已构建 {@link SqlStatement} 执行入口（完整保留表名与操作类型元数据）。 */
    SqlOps sql(SqlStatement statement);

    /**
     * 获取自定义 {@code JoyaMapper} 子接口的动态代理（支持基础 CRUD 与 {@code default} 自定义查询方法）。
     */
    <M> M mapper(Class<M> mapperType);

    /**
     * 连接级逃生舱：在<b>当前数据操作上下文所用的连接</b>上执行底层 JDBC 回调（不经过改写/观测管线，调用方自负其责）。
     *
     * <p>在 {@code JoyaClient} 上每次借还一条自动提交连接；在 {@link com.sondertara.joya.core.tx.Tx} 上则运行于
     * 该事务的连接，随事务一同提交 / 回滚——事务内不会静默落到事务之外。
     */
    <T> T withConnection(ConnectionCallback<T> action);

    /**
     * 执行轻量级 SQL 脚本流（面向测试建表与简单数据初始化的逃生舱）。
     *
     * <p>契约边界：
     * <ul>
     *   <li><b>连接归属</b>：与 {@link #withConnection} 一致，经 {@code ConnectionProvider} 借还连接——
     *       在纯 JDBC {@code JoyaClient} 上使用自动提交连接逐条执行；在 Spring/JPA 集成下若当前线程存在外层
     *       {@code @Transactional}，{@code DataSourceUtils} 会返回该事务绑定的连接；在显式 {@link com.sondertara.joya.core.tx.Tx}
     *       上运行于当前事务连接。</li>
     *   <li><b>非原子性</b>：自动提交模式下前序已执行语句不会因后序语法/约束错误回滚；即便在 {@code Tx} 内，
     *       部分数据库（如 MySQL / Oracle）执行 DDL 也会触发隐式提交。</li>
     *   <li><b>旁路扩展点</b>：不经过 {@code SqlRewriter} 与 {@code SqlExecutionListener} 观测管线。</li>
     *   <li><b>输入规模与语法范围</b>：整份脚本一次性读入内存做方言词法切分（支持注释/字符串/美元引号内分号与行首 {@code @DELIMITER} 指令），
     *       不支持超大转储文件流式执行或 SQL Server {@code GO} / Oracle 独立 {@code /} 批分隔指令；生产库版本迁移请使用 Flyway / Liquibase。</li>
     * </ul>
     */
    void script(Reader reader);

    /**
     * 执行轻量级 SQL 脚本字符串（等价于 {@code script(new StringReader(sql))}；契约边界见 {@link #script(Reader)}）。
     */
    default void script(String sql) {
        Objects.requireNonNull(sql, "sql must not be null");
        script(new StringReader(sql));
    }

    /**
     * 获取当前数据操作上下文的客户端配置（默认返回 {@link JoyaSettings#DEFAULT}）。
     *
     * <p>在 {@link com.sondertara.joya.core.tx.Tx} 上，事务提交/回滚/关闭后访问会抛出
     * {@link com.sondertara.joya.core.tx.IllegalTxStateException}，避免误用已完成的事务上下文。
     */
    default JoyaSettings settings() {
        return JoyaSettings.DEFAULT;
    }

    /**
     * 基于当前配置派生一个新的 {@link DataOps} 视图，仅调整部分 {@link JoyaSettings}（如动态表名解析器、查询超时、批大小等）。
     *
     * <p>派生视图共享底层连接来源语义与事务边界：在 {@link JoyaClient} 上返回新的 {@link JoyaClient}，
     * 在 {@link com.sondertara.joya.core.tx.Tx} 上返回受同一事务状态与所有者线程约束的操作视图。
     */
    DataOps withSettings(UnaryOperator<JoyaSettings> customizer);

    /**
     * 获取当前数据操作上下文绑定的数据库方言类型（默认返回 {@link DbType#other}）。
     *
     * <p>默认 {@code DialectStrategy.cached(dataSource)} 或 {@code fixed(...)} 策略下直接返回已缓存的方言类型；
     * 若显式配置了 {@code DialectStrategy.perConnection()} 动态路由策略，则每次调用会通过当前连接提供者探测一次。
     *
     * <p>在 {@link com.sondertara.joya.core.tx.Tx} 上，事务提交/回滚/关闭后访问同样会抛出
     * {@link com.sondertara.joya.core.tx.IllegalTxStateException}。
     */
    default DbType dbType() {
        return DbType.other;
    }
}
