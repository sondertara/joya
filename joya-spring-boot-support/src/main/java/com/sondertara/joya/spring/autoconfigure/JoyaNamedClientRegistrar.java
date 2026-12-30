package com.sondertara.joya.spring.autoconfigure;

import com.sondertara.joya.core.JoyaClient;
import com.sondertara.joya.core.kernel.support.Internal;
import com.sondertara.joya.spring.support.JoyaManagedTransactionManager;
import org.springframework.beans.BeansException;
import org.springframework.beans.factory.ListableBeanFactory;
import org.springframework.beans.factory.annotation.AnnotatedBeanDefinition;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.beans.factory.config.SingletonBeanRegistry;
import org.springframework.beans.factory.support.AbstractBeanDefinition;
import org.springframework.beans.factory.support.AutowireCandidateQualifier;
import org.springframework.beans.factory.support.BeanDefinitionRegistry;
import org.springframework.beans.factory.support.BeanDefinitionRegistryPostProcessor;
import org.springframework.beans.factory.support.RootBeanDefinition;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.core.Ordered;
import org.springframework.core.env.Environment;
import org.springframework.core.type.MethodMetadata;
import org.springframework.transaction.PlatformTransactionManager;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * 命名 {@link JoyaClient} 与自管扩展库 {@link PlatformTransactionManager} 注册器（供 Boot 3 / Boot 4 Starter 共用）。
 */
@Internal
public final class JoyaNamedClientRegistrar implements BeanDefinitionRegistryPostProcessor, Ordered {

    private final Environment environment;
    private final String autoConfigurationClassName;

    public JoyaNamedClientRegistrar(Environment environment, String autoConfigurationClassName) {
        this.environment = Objects.requireNonNull(environment, "environment must not be null");
        this.autoConfigurationClassName = Objects.requireNonNull(
                autoConfigurationClassName, "autoConfigurationClassName must not be null");
    }

    @Override
    public int getOrder() {
        return Ordered.LOWEST_PRECEDENCE - 10;
    }

    @Override
    public void postProcessBeanDefinitionRegistry(BeanDefinitionRegistry registry) throws BeansException {
        String[] registryBeanNames = null;
        String[] existingClientBeans = new String[0];
        if (registry instanceof ListableBeanFactory lbf) {
            registryBeanNames = lbf.getBeanNamesForType(JoyaClientRegistry.class, true, false);
            if (registryBeanNames.length == 0) {
                return;
            }
            existingClientBeans = lbf.getBeanNamesForType(JoyaClient.class, true, false);
        }
        JoyaProperties properties = Binder.get(environment)
                .bind("joya", JoyaProperties.class)
                .orElse(null);
        if (properties != null && !properties.isEnabled()) {
            return;
        }
        DataSourceSpec primarySpec = DataSourceSpecResolver.resolvePrimary(properties);
        String primaryName = primarySpec.name();
        qualifyAutoConfiguredPrimaryClient(registry, primaryName);
        qualifyAutoConfiguredPrimaryTxManager(registry, primaryName);

        String registryBeanName = (registryBeanNames != null && registryBeanNames.length > 0)
                ? registryBeanNames[0]
                : "joyaClientRegistry";

        if (properties != null
                && primarySpec instanceof DataSourceSpec.SelfManaged primarySelfManaged
                && primarySelfManaged.explicitlyExposesTransactionManager()
                && !hasAutoConfiguredPrimaryTxManager(registry)) {
            promoteUniqueDefaultTransactionManagerToPrimary(registry);
            registerNamedTransactionManager(registry, registryBeanName, primaryName);
        }

        List<DataSourceSpec> extras = DataSourceSpecResolver.resolveExtras(properties);
        if (extras.isEmpty()) {
            return;
        }
        for (DataSourceSpec spec : extras) {
            String name = spec.name();
            if (!hasExistingNamedClient(registry, existingClientBeans, name)) {
                String beanName = resolveUniqueBeanName(registry, name);
                RootBeanDefinition bd = new RootBeanDefinition(JoyaClient.class);
                bd.setPrimary(false);
                bd.setFactoryBeanName(registryBeanName);
                bd.setFactoryMethodName("get");
                bd.getConstructorArgumentValues().addIndexedArgumentValue(0, name);
                bd.setDependsOn(registryBeanName);
                bd.addQualifier(new AutowireCandidateQualifier(Qualifier.class, name));
                registry.registerBeanDefinition(beanName, bd);
            }
            if (spec instanceof DataSourceSpec.SelfManaged selfManaged
                    && selfManaged.explicitlyExposesTransactionManager()) {
                promoteUniqueDefaultTransactionManagerToPrimary(registry);
                registerNamedTransactionManager(registry, registryBeanName, name);
            }
        }
    }

    @Override
    public void postProcessBeanFactory(ConfigurableListableBeanFactory beanFactory) throws BeansException {
        // BeanDefinition 已在 postProcessBeanDefinitionRegistry 阶段完成注册
    }

    private void qualifyAutoConfiguredPrimaryClient(BeanDefinitionRegistry registry, String primaryName) {
        if (!registry.containsBeanDefinition("joyaClient")) {
            return;
        }
        BeanDefinition bd = registry.getBeanDefinition("joyaClient");
        if (!(bd instanceof AbstractBeanDefinition abd) || !abd.isPrimary()) {
            return;
        }
        MethodMetadata factoryMethod = (abd instanceof AnnotatedBeanDefinition annotatedBd)
                ? annotatedBd.getFactoryMethodMetadata()
                : null;
        boolean fromJoyaAutoConfig = factoryMethod != null
                ? autoConfigurationClassName.equals(factoryMethod.getDeclaringClassName())
                : autoConfigurationClassName.equals(abd.getFactoryBeanName());
        if (!fromJoyaAutoConfig) {
            return;
        }
        if (!JoyaExtensionPointResolver.extractQualifiers(abd).values().contains(primaryName)) {
            abd.addQualifier(new AutowireCandidateQualifier(Qualifier.class, primaryName));
        }
    }

    private static boolean hasAutoConfiguredPrimaryTxManager(BeanDefinitionRegistry registry) {
        if (!registry.containsBeanDefinition("transactionManager")
                || !(registry instanceof ListableBeanFactory lbf)) {
            return false;
        }
        return JoyaTransactionManagerResolver.isJoyaManagedTransactionManager(lbf, "transactionManager");
    }

    private static void qualifyAutoConfiguredPrimaryTxManager(BeanDefinitionRegistry registry, String primaryName) {
        if (!hasAutoConfiguredPrimaryTxManager(registry)) {
            return;
        }
        BeanDefinition bd = registry.getBeanDefinition("transactionManager");
        if (bd instanceof AbstractBeanDefinition abd
                && !JoyaExtensionPointResolver.extractQualifiers(abd).values().contains(primaryName)) {
            abd.addQualifier(new AutowireCandidateQualifier(Qualifier.class, primaryName));
        }
    }

    private static void promoteUniqueDefaultTransactionManagerToPrimary(BeanDefinitionRegistry registry) {
        if (!(registry instanceof ListableBeanFactory lbf)) {
            return;
        }
        String[] tmBeanNames = lbf.getBeanNamesForType(PlatformTransactionManager.class, true, false);
        List<String> externalCandidates = new ArrayList<>(tmBeanNames.length);
        for (String beanName : tmBeanNames) {
            if (!registry.containsBeanDefinition(beanName)) {
                continue;
            }
            BeanDefinition bd = registry.getBeanDefinition(beanName);
            if (bd.isPrimary()) {
                return;
            }
            if (!JoyaTransactionManagerResolver.isJoyaManagedTransactionManager(lbf, beanName)) {
                externalCandidates.add(beanName);
            }
        }
        if (externalCandidates.size() == 1) {
            registry.getBeanDefinition(externalCandidates.get(0)).setPrimary(true);
        }
    }

    private static void registerNamedTransactionManager(BeanDefinitionRegistry registry,
                                                        String registryBeanName,
                                                        String datasourceName) {
        String beanName = resolveUniqueTxManagerBeanName(registry, datasourceName);
        RootBeanDefinition bd = new RootBeanDefinition(JoyaManagedTransactionManager.class);
        bd.setPrimary(false);
        bd.setFactoryBeanName(registryBeanName);
        bd.setFactoryMethodName("transactionManager");
        bd.getConstructorArgumentValues().addIndexedArgumentValue(0, datasourceName);
        bd.setDependsOn(registryBeanName);
        bd.addQualifier(new AutowireCandidateQualifier(Qualifier.class, datasourceName));
        registry.registerBeanDefinition(beanName, bd);
    }

    private static String resolveUniqueTxManagerBeanName(BeanDefinitionRegistry registry, String datasourceName) {
        String primaryCandidate = datasourceName + "TransactionManager";
        if (!isBeanNameTaken(registry, primaryCandidate)) {
            return primaryCandidate;
        }
        String fallback = datasourceName + "JoyaTransactionManager";
        if (!isBeanNameTaken(registry, fallback)) {
            return fallback;
        }
        throw new IllegalStateException("Cannot register named PlatformTransactionManager bean for datasource '"
                + datasourceName + "': both candidate bean names ('" + primaryCandidate + "' and '" + fallback
                + "') are already in use in the Spring application context.");
    }

    private static boolean hasExistingNamedClient(BeanDefinitionRegistry registry,
                                                  String[] existingClientBeans,
                                                  String targetName) {
        for (String beanName : existingClientBeans) {
            if (beanName.equals(targetName)) {
                return true;
            }
            if (registry.containsBeanDefinition(beanName)
                    && JoyaExtensionPointResolver.extractQualifiers(registry.getBeanDefinition(beanName))
                            .values()
                            .contains(targetName)) {
                return true;
            }
        }
        return false;
    }

    private static String resolveUniqueBeanName(BeanDefinitionRegistry registry, String clientName) {
        if (!isBeanNameTaken(registry, clientName)) {
            return clientName;
        }
        String fallback = clientName + "JoyaClient";
        if (!isBeanNameTaken(registry, fallback)) {
            return fallback;
        }
        throw new IllegalStateException("Cannot register named JoyaClient bean for datasource '"
                + clientName + "': both candidate bean names ('" + clientName + "' and '" + fallback
                + "') are already in use in the Spring application context.");
    }

    private static boolean isBeanNameTaken(BeanDefinitionRegistry registry, String candidate) {
        if (registry.containsBeanDefinition(candidate) || registry.isAlias(candidate)) {
            return true;
        }
        return registry instanceof SingletonBeanRegistry sbr && sbr.containsSingleton(candidate);
    }
}
