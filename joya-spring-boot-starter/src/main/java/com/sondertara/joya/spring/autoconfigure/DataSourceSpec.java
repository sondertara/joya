package com.sondertara.joya.spring.autoconfigure;

import com.sondertara.joya.spring.autoconfigure.JoyaProperties.JoyaDataSourceProperties;
import com.sondertara.joya.spring.autoconfigure.JoyaProperties.PrimaryDataSourceProperties;
import org.jspecify.annotations.Nullable;

/**
 * 数据源配置归一化密封模型：将平铺的配置字段收敛为三种互斥的数据源来源模式，
 * 使所有条件判定、校验与装配逻辑基于 {@code switch} 穷举分支，消除散落的条件漂移。
 */
sealed interface DataSourceSpec permits DataSourceSpec.SpringPrimary, DataSourceSpec.BeanRef, DataSourceSpec.SelfManaged {

    String name();

    String propertyPath();

    boolean primary();

    JoyaDataSourceProperties properties();

    /** 复用 Spring Boot 容器原生主 {@link javax.sql.DataSource}。 */
    record SpringPrimary(
            String name,
            String propertyPath,
            @Nullable String transactionManagerBean,
            boolean strictTransactionBinding,
            PrimaryDataSourceProperties properties
    ) implements DataSourceSpec {

        @Override
        public boolean primary() {
            return true;
        }
    }

    /** 通过 {@code data-source-bean} 显式复用 Spring 容器中既有的 {@link javax.sql.DataSource} Bean。 */
    record BeanRef(
            String name,
            String propertyPath,
            boolean primary,
            String dataSourceBean,
            @Nullable String transactionManagerBean,
            boolean strictTransactionBinding,
            JoyaDataSourceProperties properties
    ) implements DataSourceSpec {
    }

    /** 由 Joya 依据连接与连接池配置自建并托管生命周期的独立 {@link javax.sql.DataSource}。 */
    record SelfManaged(
            String name,
            String propertyPath,
            boolean primary,
            @Nullable Boolean exposeTransactionManager,
            boolean healthCheck,
            JoyaDataSourceProperties properties
    ) implements DataSourceSpec {

        boolean explicitlyExposesTransactionManager() {
            return Boolean.TRUE.equals(exposeTransactionManager);
        }

        boolean allowsAutoExposePrimaryTransactionManager() {
            return primary && !Boolean.FALSE.equals(exposeTransactionManager);
        }
    }
}
