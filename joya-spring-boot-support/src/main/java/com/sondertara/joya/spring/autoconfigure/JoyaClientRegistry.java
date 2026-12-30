package com.sondertara.joya.spring.autoconfigure;

import com.sondertara.joya.core.JoyaClient;
import com.sondertara.joya.spring.support.JoyaManagedTransactionManager;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.transaction.PlatformTransactionManager;

import javax.sql.DataSource;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * 多数据源 {@link JoyaClient} 注册表：主库（默认名称 {@value #PRIMARY}）与扩展库完全同构存储。
 *
 * <pre>{@code
 * // 1. 主库操作（等价于 get("primary")）
 * joyaRegistry.primary().from(UserAccount.class).where(...).list();
 * joyaRegistry.primary().mapper(UserAccountMapper.class).findByUserName("Alice");
 *
 * // 2. 扩展库操作（名称对应 joya.datasources[i].name 的值）
 * joyaRegistry.get("order").from(UserAccount.class).where(...).list();
 * joyaRegistry.get("order").mapper(UserAccountMapper.class).findByUserName("Alice");
 *
 * // 3. 动态路由与降级
 * JoyaClient client = joyaRegistry.find(tenantKey).orElseGet(joyaRegistry::primary);
 * }</pre>
 */
public final class JoyaClientRegistry implements AutoCloseable {

    private static final Logger log = LoggerFactory.getLogger(JoyaClientRegistry.class);

    public static final String PRIMARY = "primary";

    private final String primaryName;
    private final Map<String, JoyaClient> clients;
    private final List<AutoCloseable> managedResources;
    private final Map<String, DataSource> sidecarDataSources;
    private final Map<String, DataSource> healthCheckDataSources;
    private final Map<String, JoyaManagedTransactionManager> exposedTransactionManagers;
    private final java.util.concurrent.atomic.AtomicBoolean closed = new java.util.concurrent.atomic.AtomicBoolean();

    public JoyaClientRegistry(Map<String, JoyaClient> clients) {
        this(PRIMARY, clients, List.of(), Map.of(), Map.of(), Map.of());
    }

    public JoyaClientRegistry(String primaryName, Map<String, JoyaClient> clients) {
        this(primaryName, clients, List.of(), Map.of(), Map.of(), Map.of());
    }

    JoyaClientRegistry(String primaryName,
                       Map<String, JoyaClient> clients,
                       List<AutoCloseable> managedResources,
                       Map<String, DataSource> sidecarDataSources) {
        this(primaryName, clients, managedResources, sidecarDataSources, sidecarDataSources, Map.of());
    }

    JoyaClientRegistry(String primaryName,
                       Map<String, JoyaClient> clients,
                       List<AutoCloseable> managedResources,
                       Map<String, DataSource> sidecarDataSources,
                       Map<String, JoyaManagedTransactionManager> exposedTransactionManagers) {
        this(primaryName, clients, managedResources, sidecarDataSources, sidecarDataSources, exposedTransactionManagers);
    }

    JoyaClientRegistry(String primaryName,
                       Map<String, JoyaClient> clients,
                       List<AutoCloseable> managedResources,
                       Map<String, DataSource> sidecarDataSources,
                       Map<String, DataSource> healthCheckDataSources,
                       Map<String, JoyaManagedTransactionManager> exposedTransactionManagers) {
        Objects.requireNonNull(primaryName, "primaryName must not be null");
        Objects.requireNonNull(clients, "clients must not be null");
        if (clients.isEmpty()) {
            throw new IllegalArgumentException("clients must not be empty");
        }
        if (!clients.containsKey(primaryName)) {
            throw new IllegalArgumentException(
                    "Primary client '" + primaryName + "' is not present in registered clients: " + clients.keySet());
        }
        this.primaryName = primaryName;
        this.clients = Collections.unmodifiableMap(new LinkedHashMap<>(clients));
        this.managedResources = managedResources == null ? List.of() : List.copyOf(managedResources);
        this.sidecarDataSources = sidecarDataSources == null || sidecarDataSources.isEmpty()
                ? Map.of()
                : Collections.unmodifiableMap(new LinkedHashMap<>(sidecarDataSources));
        this.healthCheckDataSources = healthCheckDataSources == null || healthCheckDataSources.isEmpty()
                ? Map.of()
                : Collections.unmodifiableMap(new LinkedHashMap<>(healthCheckDataSources));
        this.exposedTransactionManagers = exposedTransactionManagers == null || exposedTransactionManagers.isEmpty()
                ? Map.of()
                : Collections.unmodifiableMap(new LinkedHashMap<>(exposedTransactionManagers));
    }

    /**
     * 获取主数据源对应的 {@link JoyaClient}（即 {@code get(primaryName)}）。
     */
    public JoyaClient primary() {
        return get(primaryName);
    }

    /**
     * 按注册名称精确获取 {@link JoyaClient}（如 {@code "primary"}、{@code "order"}）。
     *
     * @throws IllegalArgumentException 当指定名称未注册时抛出，异常信息包含当前所有可用名称
     */
    public JoyaClient get(String name) {
        return find(name).orElseThrow(() -> new IllegalArgumentException(
                "No JoyaClient registered for name '" + name + "'. Available clients: " + clients.keySet()));
    }

    /**
     * 按注册名称安全查找 {@link JoyaClient}，适合动态路由与降级场景。
     */
    public Optional<JoyaClient> find(String name) {
        if (name == null || name.isBlank()) {
            return Optional.empty();
        }
        return Optional.ofNullable(clients.get(name));
    }

    /**
     * 返回所有已注册的客户端名称集合（只读，如 {@code ["primary", "order"]}）。
     */
    public Set<String> names() {
        return clients.keySet();
    }

    /** 返回由 Joya 自身创建并托管的旁路数据源映射（不含复用 Spring 容器的 DataSource Bean）。 */
    Map<String, DataSource> sidecarDataSources() {
        return sidecarDataSources;
    }

    /** 返回启用了 Actuator 健康检查（{@code health-check=true}）的自建托管数据源映射。 */
    Map<String, DataSource> healthCheckDataSources() {
        return healthCheckDataSources;
    }

    /** 获取主数据源对应的自管 {@link JoyaManagedTransactionManager}（仅当自建主库开启事务管理器暴露时可用）。 */
    public JoyaManagedTransactionManager primaryTransactionManager() {
        return transactionManager(primaryName);
    }

    /** 按数据源名称获取 Joya 为自建托管数据源创建的 {@link JoyaManagedTransactionManager}。 */
    public JoyaManagedTransactionManager transactionManager(String name) {
        JoyaManagedTransactionManager tm = (name == null || name.isBlank()) ? null : exposedTransactionManagers.get(name);
        if (tm == null) {
            throw new IllegalArgumentException(
                    "No Joya-managed PlatformTransactionManager registered for name '" + name
                            + "'. Available managed transaction managers: " + exposedTransactionManagers.keySet());
        }
        return tm;
    }

    /** 按数据源名称安全查找 Joya 为自建托管数据源创建的 {@link PlatformTransactionManager}。 */
    public Optional<PlatformTransactionManager> findTransactionManager(String name) {
        if (name == null || name.isBlank()) {
            return Optional.empty();
        }
        return Optional.ofNullable(exposedTransactionManagers.get(name));
    }

    @Override
    public void close() {
        if (!closed.compareAndSet(false, true)) {
            return;
        }
        Error firstError = null;
        for (int i = managedResources.size() - 1; i >= 0; i--) {
            AutoCloseable resource = managedResources.get(i);
            try {
                resource.close();
            } catch (Error err) {
                if (firstError == null) {
                    firstError = err;
                } else {
                    firstError.addSuppressed(err);
                }
            } catch (Throwable t) {
                log.warn("Failed to close Joya managed DataSource resource", t);
            }
        }
        if (firstError != null) {
            throw firstError;
        }
    }
}
