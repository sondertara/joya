package com.sondertara.joya.spring.autoconfigure;

import com.sondertara.joya.core.JoyaClient;
import com.sondertara.joya.core.kernel.support.Internal;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.boot.autoconfigure.condition.ConditionMessage;
import org.springframework.boot.autoconfigure.condition.ConditionOutcome;
import org.springframework.boot.autoconfigure.condition.SpringBootCondition;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.context.annotation.ConfigurationCondition;
import org.springframework.core.type.AnnotatedTypeMetadata;

import javax.sql.DataSource;

/**
 * Spring Boot 自动配置共用条件集合（供 Spring Boot 3 与 Spring Boot 4 Starter 共用）。
 */
@Internal
public final class JoyaAutoConfigurationConditions {

    private JoyaAutoConfigurationConditions() {
    }

    /**
     * 数据源可用性条件（运行于 {@link ConfigurationPhase#REGISTER_BEAN} 阶段，确保在 {@code DataSourceAutoConfiguration}
     * 注册完主库 {@link DataSource} BeanDefinition 后求值）：排除数据源自动配置的无库子服务在零配置下安静退让；
     * 一旦配置了自建主库、显式 {@code data-source-bean}、扩展库或错配了连接项，则正常进入装配以兑现校验提示。
     */
    public static final class OnJoyaDataSourceAvailableCondition extends SpringBootCondition
            implements ConfigurationCondition {

        @Override
        public ConfigurationPhase getConfigurationPhase() {
            return ConfigurationPhase.REGISTER_BEAN;
        }

        @Override
        public ConditionOutcome getMatchOutcome(ConditionContext context, AnnotatedTypeMetadata metadata) {
            Binder binder = Binder.get(context.getEnvironment());
            DataSourceSpec primary = DataSourceSpecResolver.resolvePrimary(binder);
            if (primary instanceof DataSourceSpec.SelfManaged) {
                return ConditionOutcome.match(ConditionMessage.forCondition("JoyaDataSource")
                        .found("self-managed primary").items("joya.primary.use-spring=false"));
            }
            if (primary instanceof DataSourceSpec.BeanRef beanRef) {
                return ConditionOutcome.match(ConditionMessage.forCondition("JoyaDataSource")
                        .found("explicit data-source-bean").items(beanRef.dataSourceBean()));
            }
            ConfigurableListableBeanFactory bf = context.getBeanFactory();
            if (bf != null && bf.getBeanNamesForType(DataSource.class, true, false).length > 0) {
                return ConditionOutcome.match(ConditionMessage.forCondition("JoyaDataSource")
                        .found("Spring DataSource bean").atAll());
            }
            if (DataSourceSpecResolver.hasExplicitDataSourceConfig(binder)) {
                return ConditionOutcome.match(ConditionMessage.forCondition("JoyaDataSource")
                        .found("explicit joya datasource properties").atAll());
            }
            return ConditionOutcome.noMatch(ConditionMessage.forCondition("JoyaDataSource")
                    .didNotFind("any Spring DataSource bean or explicit Joya DataSource configuration").atAll());
        }
    }

    /**
     * 主 {@link JoyaClient} 退让条件：仅当容器已存在名为 {@code "joyaClient"}、标记 {@code @Primary}、
     * 或未携带任何限定符的主 {@link JoyaClient} Bean 时才退让；用户仅声明带 {@code @Qualifier} 的副库客户端时，
     * 保持注册默认 {@code @Primary} 主库客户端，杜绝未限定注入点静默落到副库。
     */
    public static final class OnMissingPrimaryJoyaClientCondition extends SpringBootCondition
            implements ConfigurationCondition {

        @Override
        public ConfigurationPhase getConfigurationPhase() {
            return ConfigurationPhase.REGISTER_BEAN;
        }

        @Override
        public ConditionOutcome getMatchOutcome(ConditionContext context, AnnotatedTypeMetadata metadata) {
            ConfigurableListableBeanFactory bf = context.getBeanFactory();
            if (bf == null) {
                return ConditionOutcome.match();
            }
            if (bf.containsBean("joyaClient")) {
                return ConditionOutcome.noMatch(ConditionMessage.forCondition("PrimaryJoyaClient")
                        .found("bean named 'joyaClient'").items("joyaClient"));
            }
            for (String beanName : bf.getBeanNamesForType(JoyaClient.class, true, false)) {
                if (bf.containsBeanDefinition(beanName)) {
                    BeanDefinition bd = bf.getMergedBeanDefinition(beanName);
                    if (bd.isPrimary()) {
                        return ConditionOutcome.noMatch(ConditionMessage.forCondition("PrimaryJoyaClient")
                                .found("@Primary JoyaClient bean").items(beanName));
                    }
                }
                JoyaExtensionPointResolver.QualifierMetadata qualifiers =
                        JoyaExtensionPointResolver.extractQualifiers(bf, beanName);
                if (!qualifiers.hasAnyQualifier()) {
                    return ConditionOutcome.noMatch(ConditionMessage.forCondition("PrimaryJoyaClient")
                            .found("unqualified JoyaClient bean").items(beanName));
                }
            }
            return ConditionOutcome.match(ConditionMessage.forCondition("PrimaryJoyaClient")
                    .didNotFind("primary or unqualified JoyaClient bean").atAll());
        }
    }

    public static final class OnSqlLogOrSlowThresholdCondition extends SpringBootCondition {

        @Override
        public ConditionOutcome getMatchOutcome(ConditionContext context, AnnotatedTypeMetadata metadata) {
            Binder binder = Binder.get(context.getEnvironment());
            boolean sqlLog = binder.bind("joya.sql-log", Boolean.class).orElse(false);
            if (sqlLog) {
                return ConditionOutcome.match(ConditionMessage.forCondition("JoyaSqlLog")
                        .found("property").items("joya.sql-log=true"));
            }
            long slowThresholdMs = binder.bind("joya.slow-sql-threshold-ms", Long.class).orElse(0L);
            if (slowThresholdMs > 0L) {
                return ConditionOutcome.match(ConditionMessage.forCondition("JoyaSqlLog")
                        .found("property").items("joya.slow-sql-threshold-ms=" + slowThresholdMs));
            }
            return ConditionOutcome.noMatch(ConditionMessage.forCondition("JoyaSqlLog")
                    .didNotFind("enabled joya.sql-log or positive joya.slow-sql-threshold-ms").atAll());
        }
    }

    public static final class OnSelfManagedPrimaryTxManagerCondition extends SpringBootCondition
            implements ConfigurationCondition {

        @Override
        public ConfigurationPhase getConfigurationPhase() {
            return ConfigurationPhase.REGISTER_BEAN;
        }

        @Override
        public ConditionOutcome getMatchOutcome(ConditionContext context, AnnotatedTypeMetadata metadata) {
            Binder binder = Binder.get(context.getEnvironment());
            DataSourceSpec primary = DataSourceSpecResolver.resolvePrimary(binder);
            if (primary instanceof DataSourceSpec.SelfManaged selfManaged
                    && selfManaged.allowsAutoExposePrimaryTransactionManager()) {
                return ConditionOutcome.match(ConditionMessage.forCondition("JoyaSelfManagedPrimaryTxManager")
                        .found("self-managed primary DataSource without expose-transaction-manager=false").atAll());
            }
            return ConditionOutcome.noMatch(ConditionMessage.forCondition("JoyaSelfManagedPrimaryTxManager")
                    .because("primary DataSource is not self-managed or expose-transaction-manager is false"));
        }
    }

    public static final class OnAnySelfManagedExposeTxManagerCondition extends SpringBootCondition
            implements ConfigurationCondition {

        @Override
        public ConfigurationPhase getConfigurationPhase() {
            return ConfigurationPhase.REGISTER_BEAN;
        }

        @Override
        public ConditionOutcome getMatchOutcome(ConditionContext context, AnnotatedTypeMetadata metadata) {
            JoyaProperties properties = Binder.get(context.getEnvironment())
                    .bind("joya", JoyaProperties.class)
                    .orElse(null);
            if (properties == null || !properties.isEnabled()) {
                return ConditionOutcome.noMatch(ConditionMessage.forCondition("JoyaSidecarTxManagement")
                        .because("joya is not configured or disabled"));
            }
            for (DataSourceSpec spec : DataSourceSpecResolver.resolveAll(properties)) {
                if (spec instanceof DataSourceSpec.SelfManaged selfManaged
                        && selfManaged.explicitlyExposesTransactionManager()) {
                    return ConditionOutcome.match(ConditionMessage.forCondition("JoyaSidecarTxManagement")
                            .found(selfManaged.primary()
                                    ? "self-managed primary expose-transaction-manager=true"
                                    : "self-managed sidecar expose-transaction-manager=true")
                            .items(selfManaged.name()));
                }
            }
            return ConditionOutcome.noMatch(ConditionMessage.forCondition("JoyaSidecarTxManagement")
                    .didNotFind("any self-managed datasource with expose-transaction-manager=true").atAll());
        }
    }
}
