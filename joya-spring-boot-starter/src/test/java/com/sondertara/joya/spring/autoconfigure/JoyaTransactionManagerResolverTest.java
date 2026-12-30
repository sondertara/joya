package com.sondertara.joya.spring.autoconfigure;

import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.PlatformTransactionManager;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * R-M3 回归：Joya 自动配置必须排在主 DataSource / 事务管理器装配之后；无事务管理器时安静回退纯 JDBC 引擎。
 */
class JoyaTransactionManagerResolverTest {

    @Test
    void autoConfigurationRunsAfterDataSourceAndTransactionAutoConfiguration() {
        AutoConfiguration annotation = JoyaAutoConfiguration.class.getAnnotation(AutoConfiguration.class);
        assertNotNull(annotation, "JoyaAutoConfiguration 必须声明 @AutoConfiguration");
        List<String> afterName = List.of(annotation.afterName());
        List<String> beforeName = List.of(annotation.beforeName());
        assertTrue(afterName.contains("org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration"),
                "必须排在主 DataSource 装配之后：" + afterName);
        assertTrue(afterName.contains("org.springframework.boot.jdbc.autoconfigure.DataSourceTransactionManagerAutoConfiguration"),
                "必须排在主 DataSourceTransactionManager 装配之后：" + afterName);
        assertTrue(afterName.contains("org.springframework.boot.hibernate.autoconfigure.HibernateJpaAutoConfiguration"),
                "必须排在 HibernateJpaAutoConfiguration 装配之后：" + afterName);
        assertTrue(afterName.contains("org.springframework.boot.transaction.jta.autoconfigure.JtaAutoConfiguration"),
                "必须排在 JtaAutoConfiguration 装配之后：" + afterName);
        assertTrue(afterName.contains("org.springframework.boot.flyway.autoconfigure.FlywayAutoConfiguration"),
                "必须排在 Flyway 迁移之后：" + afterName);
        assertTrue(afterName.contains("org.springframework.boot.liquibase.autoconfigure.LiquibaseAutoConfiguration"),
                "必须排在 Liquibase 迁移之后：" + afterName);
        assertTrue(afterName.contains("org.springframework.boot.jdbc.autoconfigure.DataSourceInitializationAutoConfiguration"),
                "必须排在 SQL 初始化之后：" + afterName);
        assertTrue(beforeName.contains("org.springframework.boot.transaction.autoconfigure.TransactionAutoConfiguration"),
                "必须排在 TransactionAutoConfiguration 之前，以支持自建主库自动触发 @EnableTransactionManagement：" + beforeName);
    }

    @Test
    void missingTransactionManagerFallsBackToPlainJdbcEngine() {
        JdbcDataSource ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:resolver_probe");
        DefaultListableBeanFactory beanFactory = new DefaultListableBeanFactory();

        assertNull(JoyaTransactionManagerResolver.resolve(
                ds, beanFactory.getBeanProvider(PlatformTransactionManager.class)));
    }

    @Test
    void mismatchedRelationalManagerFailsFastByDefault_andFallsBackWhenStrictDisabled() {
        JdbcDataSource primary = new JdbcDataSource();
        primary.setURL("jdbc:h2:mem:resolver_primary");
        JdbcDataSource other = new JdbcDataSource();
        other.setURL("jdbc:h2:mem:resolver_other");
        DataSourceTransactionManager otherTm = new DataSourceTransactionManager(other);

        IllegalStateException ex = assertThrows(IllegalStateException.class,
                () -> JoyaTransactionManagerResolver.resolve(primary, List.of(otherTm)));
        assertTrue(ex.getMessage().contains("strict-transaction-binding"), ex.getMessage());

        assertNull(JoyaTransactionManagerResolver.resolve(primary, List.of(otherTm), false));
    }
}
