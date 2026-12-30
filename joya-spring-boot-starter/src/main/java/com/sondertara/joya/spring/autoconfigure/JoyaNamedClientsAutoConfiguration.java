package com.sondertara.joya.spring.autoconfigure;

import com.sondertara.joya.core.JoyaClient;
import org.springframework.beans.factory.support.BeanDefinitionRegistryPostProcessor;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.transaction.annotation.AbstractTransactionManagementConfiguration;
import org.springframework.transaction.annotation.EnableTransactionManagement;

import javax.sql.DataSource;

/**
 * Spring Boot 4 命名扩展库客户端与自管事务管理器注册自动配置（委托 {@link JoyaNamedClientRegistrar}）。
 */
@AutoConfiguration(
        after = JoyaAutoConfiguration.class,
        afterName = "org.springframework.boot.transaction.autoconfigure.TransactionAutoConfiguration"
)
@ConditionalOnClass({DataSource.class, JoyaClient.class})
@ConditionalOnProperty(prefix = "joya", name = "enabled", havingValue = "true", matchIfMissing = true)
public class JoyaNamedClientsAutoConfiguration {

    @Bean
    public static BeanDefinitionRegistryPostProcessor joyaNamedClientRegistrar(Environment environment) {
        return new JoyaNamedClientRegistrar(environment, JoyaAutoConfiguration.class.getName());
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(EnableTransactionManagement.class)
    @ConditionalOnMissingBean(AbstractTransactionManagementConfiguration.class)
    @Conditional(JoyaAutoConfigurationConditions.OnAnySelfManagedExposeTxManagerCondition.class)
    @EnableTransactionManagement(proxyTargetClass = true)
    static class SidecarTransactionManagementConfiguration {
    }
}
