package com.sondertara.joya.spring.autoconfigure;

import com.sondertara.joya.core.JoyaClient;
import com.sondertara.joya.core.kernel.observe.SqlExecutionListener;
import com.sondertara.joya.spring.support.JoyaManagedTransactionManager;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.sql.init.dependency.DatabaseInitializationDependencyConfigurer;
import org.springframework.boot.transaction.autoconfigure.TransactionManagerCustomizers;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.core.env.Environment;
import org.springframework.transaction.PlatformTransactionManager;

import javax.sql.DataSource;

/**
 * Joya Spring Boot 4 自动配置入口（主 ORM 与旁路多数据源一体）：
 * <ul>
 *   <li>主库通过 {@code joya.primary} 配置（默认 {@code use-spring=true} 复用 Spring 原生 {@link DataSource}；
 *       若容器无任何 {@link DataSource} Bean 且未显式配置自管数据源，自动退让以兼容无库微服务）；</li>
 *   <li>扩展库通过 {@code joya.datasources} 数组配置并纳入 {@link JoyaClientRegistry}，不污染全局 DataSource Bean；</li>
 *   <li>装配细节委托 {@code joya-spring-boot-support} 中的 {@link JoyaClientAssembler}。</li>
 * </ul>
 */
@AutoConfiguration(
        afterName = {
                "org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration",
                "org.springframework.boot.jdbc.autoconfigure.DataSourceTransactionManagerAutoConfiguration",
                "org.springframework.boot.hibernate.autoconfigure.HibernateJpaAutoConfiguration",
                "org.springframework.boot.transaction.jta.autoconfigure.JtaAutoConfiguration",
                "org.springframework.boot.flyway.autoconfigure.FlywayAutoConfiguration",
                "org.springframework.boot.liquibase.autoconfigure.LiquibaseAutoConfiguration",
                "org.springframework.boot.jdbc.autoconfigure.DataSourceInitializationAutoConfiguration"
        },
        beforeName = {
                "org.springframework.boot.transaction.autoconfigure.TransactionAutoConfiguration"
        }
)
@ConditionalOnClass({DataSource.class, JoyaClient.class})
@ConditionalOnProperty(prefix = "joya", name = "enabled", havingValue = "true", matchIfMissing = true)
@Conditional(JoyaAutoConfigurationConditions.OnJoyaDataSourceAvailableCondition.class)
@Import(DatabaseInitializationDependencyConfigurer.class)
@EnableConfigurationProperties(JoyaProperties.class)
public class JoyaAutoConfiguration {

    private static final Logger log = LoggerFactory.getLogger(JoyaAutoConfiguration.class);

    @Bean(destroyMethod = "close")
    @ConditionalOnMissingBean
    public JoyaClientRegistry joyaClientRegistry(
            ObjectProvider<DataSource> springDataSourceProvider,
            JoyaProperties properties,
            Environment environment,
            ConfigurableListableBeanFactory beanFactory,
            ObjectProvider<JoyaClientCustomizer> customizersProvider,
            ObjectProvider<TransactionManagerCustomizers> txManagerCustomizersProvider) {
        return new JoyaClientAssembler(
                properties,
                environment,
                springDataSourceProvider,
                beanFactory,
                managedTm -> txManagerCustomizersProvider.ifAvailable(customizers -> customizers.customize(managedTm)))
                .assemble(customizersProvider.orderedStream().toList());
    }

    @Bean
    @Primary
    @Conditional(JoyaAutoConfigurationConditions.OnMissingPrimaryJoyaClientCondition.class)
    public JoyaClient joyaClient(JoyaClientRegistry registry) {
        return registry.primary();
    }

    @Bean(name = "transactionManager")
    @Primary
    @ConditionalOnMissingBean(PlatformTransactionManager.class)
    @Conditional(JoyaAutoConfigurationConditions.OnSelfManagedPrimaryTxManagerCondition.class)
    public JoyaManagedTransactionManager joyaPrimaryTransactionManager(JoyaClientRegistry registry) {
        return registry.primaryTransactionManager();
    }

    @Bean
    @ConditionalOnMissingBean(name = "joyaSqlLogListener")
    @Conditional(JoyaAutoConfigurationConditions.OnSqlLogOrSlowThresholdCondition.class)
    public SqlExecutionListener joyaSqlLogListener(JoyaProperties properties) {
        return JoyaSqlLogSupport.createListener(log, properties);
    }
}
