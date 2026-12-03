package com.sondertara.joya.spring.autoconfigure;

import com.sondertara.joya.spring.autoconfigure.JoyaProperties.JoyaDataSourceProperties;
import com.sondertara.joya.utils.Strings;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.boot.context.properties.bind.BindHandler;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.bind.handler.NoUnboundElementsBindHandler;
import org.springframework.boot.context.properties.source.ConfigurationPropertyName;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;
import org.springframework.boot.jdbc.DataSourceBuilder;
import org.springframework.boot.jdbc.DatabaseDriver;

import javax.sql.DataSource;
import java.util.List;
import java.util.Map;

/**
 * 自建 / Spring 复用数据源的物理构造与查找（{@link JoyaAutoConfiguration} 的构造细节；
 * 语义归类与冲突校验统一收口在 {@link DataSourceSpecResolver}）。
 */
final class JoyaDataSourceFactory {

    private JoyaDataSourceFactory() {
    }

    /**
     * 解析主库数据源：优先唯一 Bean / {@code @Primary}，其次按名称（primaryName / dataSource）匹配。
     */
    static DataSource resolvePrimary(String primaryName,
                                     ObjectProvider<DataSource> springDataSourceProvider,
                                     ConfigurableListableBeanFactory beanFactory) {
        DataSource ifUnique = springDataSourceProvider.getIfUnique();
        if (ifUnique != null) {
            return ifUnique;
        }
        String[] dsBeanNames = beanFactory.getBeanNamesForType(DataSource.class);
        if (dsBeanNames.length == 0) {
            throw new IllegalStateException(
                    "joya.primary.use-spring is true, but no Spring DataSource bean was found. "
                            + "Configure spring.datasource.* (with 'spring-boot-starter-jdbc' or a connection pool on the classpath) "
                            + "or set joya.primary.use-spring=false with joya.primary.url.");
        }
        for (String candidateName : List.of(primaryName, "dataSource")) {
            for (String beanName : dsBeanNames) {
                if (beanName.equals(candidateName)) {
                    return beanFactory.getBean(beanName, DataSource.class);
                }
            }
        }
        throw new IllegalStateException(
                "joya.primary.use-spring is true, but multiple Spring DataSource beans were found ("
                        + String.join(", ", dsBeanNames)
                        + ") without a @Primary bean or a bean named '" + primaryName + "' / 'dataSource'. "
                        + "Mark your primary DataSource with @Primary or set joya.primary.use-spring=false.");
    }

    static DataSource buildSelfManaged(String propertyPath, JoyaDataSourceProperties props) {
        return buildSelfManaged(propertyPath, props != null ? props.getName() : null, props);
    }

    /**
     * 按配置构造独立数据源（连接池无关）：若底层为 {@code HikariDataSource} 且未显式指定 {@code pool-name}，
     * 在首次建连前预设默认池名（{@code joya-<name>}）；并通过 {@code Binder} 把 {@code pool-properties}
     * 子属性严格绑定到目标实例上（未知或拼写错误的属性立即失败）。
     */
    static DataSource buildSelfManaged(String propertyPath,
                                       @Nullable String clientName,
                                       JoyaDataSourceProperties props) {
        if (Strings.isBlank(props.getUrl())) {
            throw new IllegalStateException(
                    "Failed to create self-managed Joya DataSource under '" + propertyPath
                            + "': '" + propertyPath + ".url' must be specified (or configure '"
                            + propertyPath + ".data-source-bean' to reuse an existing Spring DataSource bean).");
        }
        ClassLoader classLoader = Thread.currentThread().getContextClassLoader();
        if (classLoader == null) {
            classLoader = JoyaDataSourceFactory.class.getClassLoader();
        }
        if (props.getType() == null && DataSourceBuilder.findType(classLoader) == null) {
            throw new IllegalStateException(
                    "Failed to create self-managed Joya DataSource under '" + propertyPath
                            + "': no supported connection pool implementation (such as HikariCP, Druid, DBCP2, or Tomcat JDBC) was found on the classpath. "
                            + "Ensure a supported DataSource/pool (for example HikariCP provided by 'spring-boot-starter-jdbc') is on the classpath, "
                            + "or explicitly configure '" + propertyPath + ".type'.");
        }
        String url = props.getUrl().trim();
        DataSourceBuilder<?> builder = DataSourceBuilder.create(classLoader).url(url);
        if (props.getType() != null) {
            builder.type(props.getType());
        }
        if (Strings.isNotBlank(props.getDriverClassName())) {
            builder.driverClassName(props.getDriverClassName().trim());
        } else {
            String deducedDriver = DatabaseDriver.fromJdbcUrl(url).getDriverClassName();
            if (Strings.isNotBlank(deducedDriver)) {
                builder.driverClassName(deducedDriver);
            }
        }
        if (props.getUsername() != null) {
            builder.username(props.getUsername());
        }
        if (props.getPassword() != null) {
            builder.password(props.getPassword());
        }
        DataSource dataSource = builder.build();
        Map<String, Object> poolProps = props.getPoolProperties();
        boolean hasExplicitPoolName = hasExplicitPoolName(poolProps);
        if (!hasExplicitPoolName
                && Strings.isNotBlank(clientName)
                && "com.zaxxer.hikari.HikariDataSource".equals(dataSource.getClass().getName())) {
            // 若底层恰好使用 HikariDataSource，在首次建连封板前即确立清晰可观测的默认连接池名，避免早于 Actuator 初始化建连后退化为 HikariPool-N
            new Binder(new MapConfigurationPropertySource(Map.of("pool-name", "joya-" + clientName.trim())))
                    .bind(ConfigurationPropertyName.EMPTY, Bindable.ofInstance(dataSource));
        }
        if (poolProps != null && !poolProps.isEmpty()) {
            try {
                MapConfigurationPropertySource source = new MapConfigurationPropertySource(poolProps);
                Binder binder = new Binder(source);
                BindHandler strictHandler = new NoUnboundElementsBindHandler(
                        BindHandler.DEFAULT,
                        cp -> cp == source);
                binder.bind(ConfigurationPropertyName.EMPTY, Bindable.ofInstance(dataSource), strictHandler);
            } catch (Throwable t) {
                Throwable failure = (t instanceof Error)
                        ? t
                        : new IllegalStateException(
                                "Failed to bind '" + propertyPath + ".pool-properties' properties onto DataSource of type "
                                        + dataSource.getClass().getName(), t);
                if (dataSource instanceof AutoCloseable closeable) {
                    try {
                        closeable.close();
                    } catch (Throwable closeErr) {
                        failure.addSuppressed(closeErr);
                    }
                }
                if (failure instanceof Error err) {
                    throw err;
                }
                throw (RuntimeException) failure;
            }
        }
        return dataSource;
    }

    private static boolean hasExplicitPoolName(@Nullable Map<String, Object> poolProps) {
        if (poolProps == null || poolProps.isEmpty()) {
            return false;
        }
        for (String key : poolProps.keySet()) {
            if (key == null) {
                continue;
            }
            String normalized = key.replace("-", "").replace("_", "");
            if ("poolname".equalsIgnoreCase(normalized)) {
                return true;
            }
        }
        return false;
    }
}
