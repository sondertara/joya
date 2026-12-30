package com.sondertara.joya.spring.autoconfigure;

import com.sondertara.joya.core.JoyaClient;
import com.sondertara.joya.core.config.JoyaSettings;
import com.sondertara.joya.core.config.TableNameResolver;
import com.sondertara.joya.core.kernel.dialect.DialectStrategy;
import com.sondertara.joya.core.kernel.error.SqlExceptionTranslator;
import com.sondertara.joya.core.kernel.executor.Executor;
import com.sondertara.joya.core.kernel.executor.RowMapperFactory;
import com.sondertara.joya.core.kernel.interceptor.SqlRewriter;
import com.sondertara.joya.core.kernel.observe.SqlExecutionListener;
import com.sondertara.joya.core.kernel.support.Internal;
import com.sondertara.joya.spring.autoconfigure.JoyaProperties.JoyaDataSourceProperties;
import com.sondertara.joya.spring.support.JoyaManagedTransactionManager;
import com.sondertara.joya.spring.support.SpringConnectionProvider;
import com.sondertara.joya.spring.support.SpringSqlExceptionTranslator;
import com.sondertara.joya.spring.support.SpringTxEngine;
import com.sondertara.joya.utils.Strings;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.BeansException;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.core.env.Environment;
import org.springframework.transaction.PlatformTransactionManager;

import javax.sql.DataSource;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * 组装 {@link JoyaClientRegistry}：主库 + {@code joya.datasources} 扩展库走完全相同的客户端构建流程。
 */
@Internal
public final class JoyaClientAssembler {

    private static final Logger log = LoggerFactory.getLogger(JoyaClientAssembler.class);

    private final JoyaProperties properties;
    private final @Nullable Environment environment;
    private final ObjectProvider<DataSource> springDataSourceProvider;
    private final ConfigurableListableBeanFactory beanFactory;
    private final @Nullable Consumer<PlatformTransactionManager> txManagerCustomizer;
    private final JoyaExtensionPointResolver extensionResolver;
    private @Nullable List<PlatformTransactionManager> cachedExternalTxManagers;

    public JoyaClientAssembler(JoyaProperties properties,
                               @Nullable Environment environment,
                               ObjectProvider<DataSource> springDataSourceProvider,
                               ConfigurableListableBeanFactory beanFactory) {
        this(properties, environment, springDataSourceProvider, beanFactory, null);
    }

    public JoyaClientAssembler(JoyaProperties properties,
                               @Nullable Environment environment,
                               ObjectProvider<DataSource> springDataSourceProvider,
                               ConfigurableListableBeanFactory beanFactory,
                               @Nullable Consumer<PlatformTransactionManager> txManagerCustomizer) {
        this.properties = properties;
        this.environment = environment;
        this.springDataSourceProvider = springDataSourceProvider;
        this.beanFactory = beanFactory;
        this.txManagerCustomizer = txManagerCustomizer;
        this.extensionResolver = new JoyaExtensionPointResolver(beanFactory);
    }

    private List<PlatformTransactionManager> externalTxManagers() {
        if (cachedExternalTxManagers == null) {
            cachedExternalTxManagers = JoyaTransactionManagerResolver.resolveExternalManagers(beanFactory);
        }
        return cachedExternalTxManagers;
    }

    public JoyaClientRegistry assemble(List<JoyaClientCustomizer> customizers) {
        Map<String, JoyaClient> clients = new LinkedHashMap<>();
        Map<String, DataSource> sidecarDataSources = new LinkedHashMap<>();
        Map<String, DataSource> healthCheckDataSources = new LinkedHashMap<>();
        Map<String, JoyaManagedTransactionManager> exposedTransactionManagers = new LinkedHashMap<>();
        List<AutoCloseable> managedResources = new ArrayList<>();

        try {
            List<DataSourceSpec> specs = DataSourceSpecResolver.resolveAndValidateAll(properties, environment);
            String primaryName = specs.get(0).name();

            for (DataSourceSpec spec : specs) {
                DataSource dataSource;
                PlatformTransactionManager txManager;
                if (spec instanceof DataSourceSpec.SpringPrimary springPrimary) {
                    dataSource = JoyaDataSourceFactory.resolvePrimary(
                            springPrimary.name(), springDataSourceProvider, beanFactory);
                    txManager = resolveTxManager(
                            springPrimary.propertyPath(),
                            springPrimary.transactionManagerBean(),
                            dataSource,
                            false,
                            springPrimary.strictTransactionBinding());
                } else if (spec instanceof DataSourceSpec.BeanRef beanRef) {
                    dataSource = resolveDataSourceBean(beanRef.propertyPath(), beanRef.dataSourceBean());
                    txManager = resolveTxManager(
                            beanRef.propertyPath(),
                            beanRef.transactionManagerBean(),
                            dataSource,
                            !beanRef.primary(),
                            beanRef.strictTransactionBinding());
                } else if (spec instanceof DataSourceSpec.SelfManaged selfManaged) {
                    dataSource = JoyaDataSourceFactory.buildSelfManaged(
                            selfManaged.propertyPath(), selfManaged.name(), selfManaged.properties());
                    if (dataSource instanceof AutoCloseable closeable) {
                        managedResources.add(closeable);
                    }
                    sidecarDataSources.put(selfManaged.name(), dataSource);
                    if (selfManaged.healthCheck()) {
                        healthCheckDataSources.put(selfManaged.name(), dataSource);
                    }
                    if (shouldExposeManagedTransactionManager(selfManaged)) {
                        JoyaManagedTransactionManager managedTm = createManagedTransactionManager(dataSource);
                        txManager = managedTm;
                        exposedTransactionManagers.put(selfManaged.name(), managedTm);
                    } else {
                        txManager = null;
                    }
                } else {
                    throw new IllegalStateException("Unsupported DataSourceSpec: " + spec);
                }
                clients.put(spec.name(), buildClient(spec.name(), spec.properties(), dataSource, txManager, customizers));
            }

            return new JoyaClientRegistry(
                    primaryName, clients, managedResources, sidecarDataSources,
                    healthCheckDataSources, exposedTransactionManagers);
        } catch (RuntimeException | Error failure) {
            closeManagedResourcesAfterFailure(managedResources, failure);
            throw failure;
        }
    }

    private DataSource resolveDataSourceBean(String propertyPath, String beanName) {
        String trimmed = beanName.trim();
        if (!beanFactory.containsBean(trimmed)) {
            throw new IllegalStateException("Configured '" + propertyPath + ".data-source-bean' ('"
                    + trimmed + "') was not found in the Spring application context.");
        }
        try {
            return beanFactory.getBean(trimmed, DataSource.class);
        } catch (BeansException ex) {
            throw new IllegalStateException("Configured '" + propertyPath + ".data-source-bean' ('"
                    + trimmed + "') could not be resolved as a javax.sql.DataSource.", ex);
        }
    }

    private boolean shouldExposeManagedTransactionManager(DataSourceSpec.SelfManaged selfManaged) {
        if (!selfManaged.primary()) {
            return selfManaged.explicitlyExposesTransactionManager();
        }
        boolean autoConfiguredPrimaryTmBean =
                beanFactory.containsBeanDefinition("transactionManager")
                        && JoyaTransactionManagerResolver.isJoyaManagedTransactionManager(
                                beanFactory, "transactionManager");
        return selfManaged.explicitlyExposesTransactionManager()
                || autoConfiguredPrimaryTmBean
                || (selfManaged.allowsAutoExposePrimaryTransactionManager()
                        && !JoyaTransactionManagerResolver.hasExternalTransactionManager(beanFactory));
    }

    private JoyaManagedTransactionManager createManagedTransactionManager(DataSource dataSource) {
        JoyaManagedTransactionManager managedTm = new JoyaManagedTransactionManager(dataSource);
        if (txManagerCustomizer != null) {
            txManagerCustomizer.accept(managedTm);
        }
        return managedTm;
    }

    private @Nullable PlatformTransactionManager resolveTxManager(String propertyPath,
                                                                  @Nullable String transactionManagerBean,
                                                                  DataSource targetDataSource,
                                                                  boolean optionalMatch,
                                                                  boolean strict) {
        if (Strings.isNotBlank(transactionManagerBean)) {
            return resolveExplicitTxManager(propertyPath, transactionManagerBean, targetDataSource);
        }
        return optionalMatch
                ? JoyaTransactionManagerResolver.resolveOptional(targetDataSource, externalTxManagers())
                : JoyaTransactionManagerResolver.resolve(targetDataSource, externalTxManagers(), strict);
    }

    private PlatformTransactionManager resolveExplicitTxManager(String propertyPath,
                                                                String beanName,
                                                                DataSource targetDataSource) {
        String trimmed = beanName.trim();
        if (!beanFactory.containsBean(trimmed)) {
            throw new IllegalStateException("Configured '" + propertyPath + ".transaction-manager-bean' ('"
                    + trimmed + "') was not found in the Spring application context.");
        }
        PlatformTransactionManager tm;
        try {
            tm = beanFactory.getBean(trimmed, PlatformTransactionManager.class);
        } catch (BeansException ex) {
            throw new IllegalStateException("Configured '" + propertyPath + ".transaction-manager-bean' ('"
                    + trimmed + "') could not be resolved as a PlatformTransactionManager.", ex);
        }
        return JoyaTransactionManagerResolver.verifyExplicit(propertyPath, trimmed, tm, targetDataSource);
    }

    private JoyaClient buildClient(String clientName,
                                   JoyaDataSourceProperties dsProps,
                                   DataSource dataSource,
                                   PlatformTransactionManager txManager,
                                   List<JoyaClientCustomizer> customizers) {
        JoyaSettings settings = JoyaSettingsFactory.settings(properties, dsProps);
        TableNameResolver tableNameResolver =
                extensionResolver.singleForClient(TableNameResolver.class, clientName);
        if (tableNameResolver != null) {
            settings = settings.withTableNameResolver(tableNameResolver);
        }
        if ((dsProps != null && dsProps.getDialect() != null && Boolean.TRUE.equals(dsProps.getDynamicDialect()))
                || (properties.getDialect() != null && properties.isDynamicDialect())) {
            log.warn("[Joya] Both 'dialect' and 'dynamic-dialect=true' are configured on datasource '{}'; "
                    + "'dynamic-dialect' takes precedence and 'dialect' will be ignored.", clientName);
        }
        DialectStrategy dialectStrategy = JoyaSettingsFactory.dialectStrategy(properties, dsProps, dataSource);

        // 扩展点按类型 + @Qualifier(clientName) 路由：无限定符的 Bean 对所有客户端生效，带限定符的只对同名客户端生效
        JoyaClient.Builder builder = JoyaClient.builder(dataSource)
                .clientName(clientName)
                .settings(settings)
                .dialectStrategy(dialectStrategy)
                .rewriters(extensionResolver.forClient(SqlRewriter.class, clientName))
                .executionListeners(extensionResolver.forClient(SqlExecutionListener.class, clientName));
        Executor.Factory executorFactory =
                extensionResolver.singleForClient(Executor.Factory.class, clientName);
        if (executorFactory != null) {
            builder.executorFactory(executorFactory);
        }
        RowMapperFactory rowMapperFactory =
                extensionResolver.singleForClient(RowMapperFactory.class, clientName);
        if (rowMapperFactory != null) {
            builder.rowMapperFactory(rowMapperFactory);
        }
        SqlExceptionTranslator exceptionTranslator =
                extensionResolver.singleForClient(SqlExceptionTranslator.class, clientName);
        builder.exceptionTranslator(exceptionTranslator != null
                ? exceptionTranslator
                : new SpringSqlExceptionTranslator(dataSource));

        if (txManager != null) {
            // 初始传 0，由 JoyaClient.build() 按 JoyaClientCustomizer 执行后的最终 JoyaSettings 下沉默认查询超时
            SpringConnectionProvider connectionProvider = new SpringConnectionProvider(dataSource, 0);
            SpringTxEngine txEngine = new SpringTxEngine(dataSource, txManager);
            builder.connectionProvider(connectionProvider).txEngine(txEngine);
        }

        for (JoyaClientCustomizer customizer : customizers) {
            customizer.customize(clientName, dataSource, builder);
        }
        return builder.build();
    }

    private static void closeManagedResourcesAfterFailure(List<AutoCloseable> managedResources, Throwable failure) {
        for (int index = managedResources.size() - 1; index >= 0; index--) {
            try {
                managedResources.get(index).close();
            } catch (Throwable closeFailure) {
                if (closeFailure != failure) {
                    failure.addSuppressed(closeFailure);
                }
            }
        }
    }
}
