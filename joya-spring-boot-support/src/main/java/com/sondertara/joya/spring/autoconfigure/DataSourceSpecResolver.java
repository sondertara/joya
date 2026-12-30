package com.sondertara.joya.spring.autoconfigure;

import com.sondertara.joya.spring.autoconfigure.JoyaProperties.JoyaDataSourceProperties;
import com.sondertara.joya.spring.autoconfigure.JoyaProperties.PrimaryDataSourceProperties;
import com.sondertara.joya.utils.Strings;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.core.env.Environment;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * {@link DataSourceSpec} 单一归类与校验入口：
 * <ul>
 *   <li>配置期条件与注册器通过 {@link #resolvePrimary} / {@link #resolveExtras} / {@link #resolveAll} 读取规范化模式；</li>
 *   <li>客户端装配期通过 {@link #resolveAndValidateAll} 一次性完成重名检查、冲突属性拦截与事务/连接池前置校验。</li>
 * </ul>
 */
final class DataSourceSpecResolver {

    private static final Logger log = LoggerFactory.getLogger(DataSourceSpecResolver.class);

    private DataSourceSpecResolver() {
    }

    static DataSourceSpec resolvePrimary(Binder binder) {
        PrimaryDataSourceProperties props = new PrimaryDataSourceProperties();
        props.setName(binder.bind("joya.primary.name", String.class).orElse(JoyaClientRegistry.PRIMARY));
        props.setUseSpring(binder.bind("joya.primary.use-spring", Boolean.class).orElse(true));
        props.setDataSourceBean(binder.bind("joya.primary.data-source-bean", String.class).orElse(null));
        props.setTransactionManagerBean(binder.bind("joya.primary.transaction-manager-bean", String.class).orElse(null));
        props.setExposeTransactionManager(binder.bind("joya.primary.expose-transaction-manager", Boolean.class).orElse(null));
        props.setStrictTransactionBinding(binder.bind("joya.primary.strict-transaction-binding", Boolean.class).orElse(true));
        props.setHealthCheck(binder.bind("joya.primary.health-check", Boolean.class).orElse(true));
        return toPrimarySpec(props);
    }

    static DataSourceSpec resolvePrimary(JoyaProperties properties) {
        PrimaryDataSourceProperties primaryProps = properties != null && properties.getPrimary() != null
                ? properties.getPrimary()
                : new PrimaryDataSourceProperties();
        return toPrimarySpec(primaryProps);
    }

    static List<DataSourceSpec> resolveExtras(JoyaProperties properties) {
        if (properties == null || properties.getDatasources() == null || properties.getDatasources().isEmpty()) {
            return List.of();
        }
        String primaryName = resolvePrimary(properties).name();
        Set<String> seen = new HashSet<>();
        seen.add(primaryName);
        List<DataSourceSpec> extras = new ArrayList<>(properties.getDatasources().size());
        for (int index = 0; index < properties.getDatasources().size(); index++) {
            JoyaDataSourceProperties dsProps = properties.getDatasources().get(index);
            String name = dsProps.getName() == null ? "" : dsProps.getName().trim();
            if (name.isEmpty() || !seen.add(name)) {
                continue;
            }
            extras.add(toExtraSpec("joya.datasources[" + index + "]", name, dsProps));
        }
        return List.copyOf(extras);
    }

    static List<DataSourceSpec> resolveAll(JoyaProperties properties) {
        DataSourceSpec primary = resolvePrimary(properties);
        List<DataSourceSpec> extras = resolveExtras(properties);
        List<DataSourceSpec> all = new ArrayList<>(1 + extras.size());
        all.add(primary);
        all.addAll(extras);
        return List.copyOf(all);
    }

    static List<DataSourceSpec> resolveAndValidateAll(JoyaProperties properties, @Nullable Environment environment) {
        PrimaryDataSourceProperties primaryProps = properties.getPrimary() != null
                ? properties.getPrimary()
                : new PrimaryDataSourceProperties();
        DataSourceSpec primary = toPrimarySpec(primaryProps);
        validateSpec(primary, environment);

        List<JoyaDataSourceProperties> extraProps = properties.getDatasources();
        List<DataSourceSpec> specs = new ArrayList<>(1 + (extraProps == null ? 0 : extraProps.size()));
        specs.add(primary);

        if (extraProps != null) {
            Set<String> seen = new HashSet<>();
            seen.add(primary.name());
            for (int index = 0; index < extraProps.size(); index++) {
                JoyaDataSourceProperties dsProps = extraProps.get(index);
                String name = dsProps.getName() == null ? "" : dsProps.getName().trim();
                if (name.isEmpty()) {
                    throw new IllegalArgumentException("Each item in joya.datasources must specify a non-empty 'name'.");
                }
                if (!seen.add(name)) {
                    throw new IllegalArgumentException("Duplicate Joya datasource name '" + name + "'.");
                }
                DataSourceSpec extra = toExtraSpec("joya.datasources[" + index + "]", name, dsProps);
                validateSpec(extra, environment);
                specs.add(extra);
            }
        }
        return List.copyOf(specs);
    }

    static boolean hasExplicitDataSourceConfig(Binder binder) {
        return binder.bind("joya.primary.url", String.class).isBound()
                || binder.bind("joya.primary.jndi-name", String.class).isBound()
                || binder.bind("joya.datasources[0].name", String.class).isBound()
                || binder.bind("joya.datasources[0].url", String.class).isBound()
                || binder.bind("joya.datasources[0].data-source-bean", String.class).isBound();
    }

    private static DataSourceSpec toPrimarySpec(PrimaryDataSourceProperties props) {
        String primaryName = Strings.isBlank(props.getName())
                ? JoyaClientRegistry.PRIMARY
                : props.getName().trim();
        if (Strings.isNotBlank(props.getDataSourceBean())) {
            return new DataSourceSpec.BeanRef(
                    primaryName,
                    "joya.primary",
                    true,
                    props.getDataSourceBean().trim(),
                    normalizeOptional(props.getTransactionManagerBean()),
                    props.isStrictTransactionBinding(),
                    props);
        }
        if (props.isUseSpring()) {
            return new DataSourceSpec.SpringPrimary(
                    primaryName,
                    "joya.primary",
                    normalizeOptional(props.getTransactionManagerBean()),
                    props.isStrictTransactionBinding(),
                    props);
        }
        return new DataSourceSpec.SelfManaged(
                primaryName,
                "joya.primary",
                true,
                props.getExposeTransactionManager(),
                props.isHealthCheck(),
                props);
    }

    private static DataSourceSpec toExtraSpec(String propertyPath, String name, JoyaDataSourceProperties props) {
        if (Strings.isNotBlank(props.getDataSourceBean())) {
            return new DataSourceSpec.BeanRef(
                    name,
                    propertyPath,
                    false,
                    props.getDataSourceBean().trim(),
                    normalizeOptional(props.getTransactionManagerBean()),
                    false,
                    props);
        }
        return new DataSourceSpec.SelfManaged(
                name,
                propertyPath,
                false,
                props.getExposeTransactionManager(),
                props.isHealthCheck(),
                props);
    }

    private static void validateSpec(DataSourceSpec spec, @Nullable Environment environment) {
        if (spec instanceof DataSourceSpec.SpringPrimary springPrimary) {
            PrimaryDataSourceProperties props = springPrimary.properties();
            if (Boolean.TRUE.equals(props.getExposeTransactionManager())) {
                throw new IllegalStateException(
                        "Conflicting Joya DataSource configuration under 'joya.primary': "
                                + "'expose-transaction-manager=true' is only valid for self-managed DataSources "
                                + "(set 'use-spring=false', or let Spring Boot manage the primary transactionManager).");
            }
            if (!props.isHealthCheck()) {
                throw new IllegalStateException(
                        "Conflicting Joya DataSource configuration under 'joya.primary': "
                                + "'health-check=false' is only valid for self-managed DataSources "
                                + "(Spring Boot manages health checks for Spring DataSource beans).");
            }
            if (hasCustomConnectionConfig(props, environment)) {
                log.warn("[Joya] 'joya.primary.use-spring' is true: custom connection/pool properties under 'joya.primary' "
                        + "(url/username/password/driver-class-name/type/pool-properties) will be ignored and Spring's native DataSource will be used instead. "
                        + "Set 'joya.primary.use-spring=false' if you want to use the custom primary datasource.");
            }
        } else if (spec instanceof DataSourceSpec.BeanRef beanRef) {
            validateBeanReference(beanRef, environment);
        } else if (spec instanceof DataSourceSpec.SelfManaged selfManaged) {
            validateSelfManaged(selfManaged, environment);
        }
    }

    private static void validateBeanReference(DataSourceSpec.BeanRef ref, @Nullable Environment environment) {
        JoyaDataSourceProperties props = ref.properties();
        String propertyPath = ref.propertyPath();
        List<String> conflicts = new ArrayList<>();
        if (Strings.isNotBlank(props.getUrl())) {
            conflicts.add(propertyPath + ".url");
        }
        if (Strings.isNotBlank(props.getUsername())) {
            conflicts.add(propertyPath + ".username");
        }
        if (Strings.isNotBlank(props.getPassword())) {
            conflicts.add(propertyPath + ".password");
        }
        if (Strings.isNotBlank(props.getDriverClassName())) {
            conflicts.add(propertyPath + ".driver-class-name");
        }
        if (props.getType() != null) {
            conflicts.add(propertyPath + ".type");
        }
        if (props.getPoolProperties() != null && !props.getPoolProperties().isEmpty()) {
            conflicts.add(propertyPath + ".pool-properties");
        }
        if (Boolean.TRUE.equals(props.getExposeTransactionManager())) {
            conflicts.add(propertyPath + ".expose-transaction-manager");
        }
        if (!props.isHealthCheck()) {
            conflicts.add(propertyPath + ".health-check");
        }
        conflicts.addAll(collectUnsupportedJndiOrXa(propertyPath, environment));
        if (!conflicts.isEmpty()) {
            throw new IllegalStateException(
                    "Conflicting Joya DataSource configuration under '" + propertyPath + "': "
                            + "'data-source-bean' cannot be combined with connection/pool properties ("
                            + String.join(", ", conflicts) + ").");
        }
    }

    private static void validateSelfManaged(DataSourceSpec.SelfManaged selfManaged, @Nullable Environment environment) {
        JoyaDataSourceProperties props = selfManaged.properties();
        String propertyPath = selfManaged.propertyPath();
        if (Strings.isNotBlank(props.getTransactionManagerBean())) {
            if (selfManaged.primary()) {
                throw new IllegalStateException(
                        "Conflicting Joya DataSource configuration under 'joya.primary': "
                                + "'transaction-manager-bean' cannot be used with self-managed primary DataSource; "
                                + "set 'use-spring=true' or specify 'data-source-bean'.");
            }
            throw new IllegalStateException(
                    "Conflicting Joya DataSource configuration under '" + propertyPath + "': "
                            + "'transaction-manager-bean' requires 'data-source-bean' to be specified.");
        }
        List<String> unsupportedProperties = collectUnsupportedJndiOrXa(propertyPath, environment);
        if (!unsupportedProperties.isEmpty()) {
            throw new IllegalStateException(
                    "Unsupported self-managed Joya DataSource configuration: "
                            + String.join(", ", unsupportedProperties)
                            + ". JNDI and XA are not implemented for DataSources created by Joya; "
                            + "remove these properties and configure JDBC 'url'/'type' instead. "
                            + "To reuse a Spring-managed primary DataSource, set 'joya.primary.use-spring=true'.");
        }
        if (Strings.isBlank(props.getUrl())) {
            throw new IllegalStateException(
                    "Failed to create self-managed Joya DataSource under '" + propertyPath
                            + "': '" + propertyPath + ".url' must be specified (or configure '"
                            + propertyPath + ".data-source-bean' to reuse an existing Spring DataSource bean).");
        }
    }

    private static boolean hasCustomConnectionConfig(PrimaryDataSourceProperties props,
                                                     @Nullable Environment environment) {
        return Strings.isNotBlank(props.getUrl())
                || Strings.isNotBlank(props.getUsername())
                || Strings.isNotBlank(props.getPassword())
                || Strings.isNotBlank(props.getDriverClassName())
                || props.getType() != null
                || (props.getPoolProperties() != null && !props.getPoolProperties().isEmpty())
                || !collectUnsupportedJndiOrXa("joya.primary", environment).isEmpty();
    }

    private static List<String> collectUnsupportedJndiOrXa(String propertyPath, @Nullable Environment environment) {
        if (environment == null) {
            return List.of();
        }
        Binder binder = Binder.get(environment);
        List<String> found = new ArrayList<>();
        String jndi = binder.bind(propertyPath + ".jndi-name", String.class).orElse(null);
        if (Strings.isNotBlank(jndi)) {
            found.add(propertyPath + ".jndi-name");
        }
        String xaClass = binder.bind(propertyPath + ".xa.data-source-class-name", String.class).orElse(null);
        if (Strings.isNotBlank(xaClass)) {
            found.add(propertyPath + ".xa.data-source-class-name");
        }
        Map<?, ?> xaProps = binder.bind(propertyPath + ".xa.properties", Map.class).orElse(null);
        if (xaProps != null && !xaProps.isEmpty()) {
            found.add(propertyPath + ".xa.properties");
        }
        return found;
    }

    private static @Nullable String normalizeOptional(@Nullable String value) {
        return Strings.isBlank(value) ? null : value.trim();
    }
}
