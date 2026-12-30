package com.sondertara.joya.spring.autoconfigure;

import com.sondertara.joya.core.JoyaClient;
import com.sondertara.joya.core.kernel.support.Internal;
import org.springframework.boot.sql.init.dependency.AbstractBeansOfTypeDependsOnDatabaseInitializationDetector;

import java.util.Set;

/**
 * 声明容器内所有 {@link JoyaClientRegistry} 与 {@link JoyaClient} Bean（含用户自定义 {@code @Bean JoyaClient}）
 * 必须在 Spring Boot 数据库初始化器（Flyway / Liquibase / {@code schema.sql}）之后实例化。
 */
@Internal
public final class JoyaDependsOnDatabaseInitializationDetector
        extends AbstractBeansOfTypeDependsOnDatabaseInitializationDetector {

    @Override
    protected Set<Class<?>> getDependsOnDatabaseInitializationBeanTypes() {
        return Set.of(JoyaClientRegistry.class, JoyaClient.class);
    }
}
