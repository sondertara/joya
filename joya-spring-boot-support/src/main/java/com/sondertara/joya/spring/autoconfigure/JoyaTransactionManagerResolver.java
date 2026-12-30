package com.sondertara.joya.spring.autoconfigure;

import com.sondertara.joya.spring.support.JpaTransactionManagerSupport;
import com.sondertara.joya.spring.support.JoyaManagedTransactionManager;
import com.sondertara.joya.spring.support.SpringTxEngine;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ListableBeanFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.core.annotation.AnnotationAwareOrderComparator;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.ResourceTransactionManager;

import javax.sql.DataSource;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

/**
 * 主库 Spring 事务管理器解析：精确匹配优先、歧义失败、JPA 只读校验（绝不改写用户 Bean）。
 */
final class JoyaTransactionManagerResolver {

    private static final Logger log = LoggerFactory.getLogger(JoyaTransactionManagerResolver.class);

    private JoyaTransactionManagerResolver() {
    }

    /**
     * 以强类型（{@code allowFactoryBeanInit = false}，不触发 Bean 实例化）判断指定 Bean 是否为 Joya 自管事务管理器，
     * 避免装配期循环依赖且不依赖任何方法名或属性字符串约定。
     */
    static boolean isJoyaManagedTransactionManager(ListableBeanFactory beanFactory, String beanName) {
        if (beanFactory == null) {
            return false;
        }
        Class<?> beanType = beanFactory.getType(beanName, false);
        return beanType != null && JoyaManagedTransactionManager.class.isAssignableFrom(beanType);
    }

    /** 检查容器是否存在任何外部（非 Joya 自管）{@link PlatformTransactionManager} Bean 定义。 */
    static boolean hasExternalTransactionManager(ListableBeanFactory beanFactory) {
        if (beanFactory == null) {
            return false;
        }
        for (String name : beanFactory.getBeanNamesForType(PlatformTransactionManager.class, true, false)) {
            if (!isJoyaManagedTransactionManager(beanFactory, name)) {
                return true;
            }
        }
        return false;
    }

    /** 仅解析外部 {@link PlatformTransactionManager} Bean（跳过 Joya 自身工厂方法注册的 TM，彻底消除循环依赖）。 */
    static List<PlatformTransactionManager> resolveExternalManagers(ConfigurableListableBeanFactory beanFactory) {
        if (beanFactory == null) {
            return List.of();
        }
        String[] names = beanFactory.getBeanNamesForType(PlatformTransactionManager.class, true, false);
        if (names.length == 0) {
            return List.of();
        }
        List<PlatformTransactionManager> result = new ArrayList<>(names.length);
        for (String name : names) {
            if (isJoyaManagedTransactionManager(beanFactory, name)) {
                continue;
            }
            result.add(beanFactory.getBean(name, PlatformTransactionManager.class));
        }
        AnnotationAwareOrderComparator.sort(result);
        return result;
    }

    /**
     * 解析规则：
     * <ol>
     *   <li>{@link ResourceTransactionManager#getResourceFactory()} 与主 DataSource 精确匹配者优先，多个匹配视为配置歧义；</li>
     *   <li>其次接受已显式绑定同一 DataSource 的 {@code JpaTransactionManager}；</li>
     *   <li>未绑定 / 不匹配 / JTA 明确告警或失败，返回 {@code null} 表示回退纯 JDBC 事务引擎。</li>
     * </ol>
     */
    static PlatformTransactionManager resolve(DataSource primaryDataSource,
                                              ObjectProvider<PlatformTransactionManager> txManagerProvider) {
        return resolve(primaryDataSource, txManagerProvider.orderedStream().toList(), true);
    }

    static PlatformTransactionManager resolve(DataSource primaryDataSource,
                                              List<PlatformTransactionManager> managers) {
        return resolve(primaryDataSource, managers, true);
    }

    static PlatformTransactionManager resolve(DataSource primaryDataSource,
                                              List<PlatformTransactionManager> managers,
                                              boolean strict) {
        if (managers == null || managers.isEmpty()) {
            log.info("No Spring PlatformTransactionManager found; Joya uses its plain JDBC transaction engine "
                    + "and @Transactional connection sharing is disabled.");
            return null;
        }

        PlatformTransactionManager matched = findMatchingManager(managers, primaryDataSource, "the primary DataSource");
        if (matched != null) {
            return matched;
        }

        for (PlatformTransactionManager tm : managers) {
            if (JpaTransactionManagerSupport.isJta(tm)) {
                throw new IllegalStateException(
                        "JTA transactions are not supported by Joya; configure a DataSourceTransactionManager "
                                + "or a JpaTransactionManager with setDataSource(...) instead of "
                                + tm.getClass().getName());
            }
        }

        List<PlatformTransactionManager> mismatchedRelational = new ArrayList<>();
        for (PlatformTransactionManager tm : managers) {
            if (isRelationalTransactionManager(tm)) {
                mismatchedRelational.add(tm);
            }
        }
        if (strict && !mismatchedRelational.isEmpty()) {
            String details = mismatchedRelational.stream()
                    .map(tm -> JpaTransactionManagerSupport.isJpa(tm)
                            ? tm.getClass().getName() + " (unbound or bound to a different DataSource)"
                            : tm.getClass().getName() + " (bound to a different DataSource/proxy)")
                    .collect(Collectors.joining(", "));
            throw new IllegalStateException(
                    "Strict transaction binding failed for primary DataSource (" + primaryDataSource
                            + "): found relational Spring transaction manager(s) [" + details
                            + "] that do not match the primary DataSource bean, which would silently disable "
                            + "@Transactional connection sharing. Fix options: "
                            + "(1) bind the transaction manager to the exact primary DataSource bean "
                            + "(or call setDataSource(primaryDataSource) on JpaTransactionManager); "
                            + "(2) explicitly specify 'joya.primary.transaction-manager-bean'; or "
                            + "(3) set 'joya.primary.strict-transaction-binding=false' if Joya should run "
                            + "independently with its plain JDBC engine.");
        }
        for (PlatformTransactionManager tm : managers) {
            if (JpaTransactionManagerSupport.isJpa(tm)) {
                log.warn("Found JpaTransactionManager [{}] without a DataSource bound to the primary DataSource; "
                                + "Joya will not share @Transactional connections with it. Configure it with "
                                + "setDataSource(primaryDataSource) if connection sharing is required.",
                        tm.getClass().getName());
            } else {
                log.warn("Found Spring PlatformTransactionManager [{}] whose resourceFactory does not match primary DataSource; "
                                + "Joya will use a plain JDBC TxEngine and @Transactional connection sharing is disabled. "
                                + "Configure a DataSourceTransactionManager bound to the primary DataSource.",
                        tm.getClass().getName());
            }
        }
        return null;
    }

    private static boolean isRelationalTransactionManager(PlatformTransactionManager tm) {
        if (JpaTransactionManagerSupport.isJpa(tm) || tm instanceof DataSourceTransactionManager) {
            return true;
        }
        return tm instanceof ResourceTransactionManager rtm && rtm.getResourceFactory() instanceof DataSource;
    }

    /**
     * 扩展数据源可选事务管理器解析：仅当容器存在明确匹配该 {@link DataSource} 的事务管理器时返回；无匹配时安静返回 {@code null}。
     */
    static PlatformTransactionManager resolveOptional(DataSource dataSource,
                                                      ObjectProvider<PlatformTransactionManager> txManagerProvider) {
        if (dataSource == null || txManagerProvider == null) {
            return null;
        }
        return resolveOptional(dataSource, txManagerProvider.orderedStream().toList());
    }

    static PlatformTransactionManager resolveOptional(DataSource dataSource,
                                                      List<PlatformTransactionManager> managers) {
        if (dataSource == null || managers == null || managers.isEmpty()) {
            return null;
        }
        return findMatchingManager(managers, dataSource, "DataSource");
    }

    private static PlatformTransactionManager findMatchingManager(List<PlatformTransactionManager> managers,
                                                                    DataSource targetDataSource,
                                                                    String targetLabel) {
        List<PlatformTransactionManager> exact = managers.stream()
                .filter(tm -> matchesResourceManager(tm, targetDataSource))
                .toList();
        if (exact.size() > 1) {
            throw new IllegalStateException("Multiple Spring transaction managers match " + targetLabel + " ("
                    + targetDataSource + "): " + exact + ". Configure a single transaction manager or specify transaction-manager-bean.");
        }
        if (exact.size() == 1) {
            return exact.get(0);
        }

        List<PlatformTransactionManager> jpaBound = managers.stream()
                .filter(tm -> matchesJpaManager(tm, targetDataSource))
                .toList();
        if (jpaBound.size() > 1) {
            throw new IllegalStateException("Multiple JpaTransactionManagers are bound to " + targetLabel + " ("
                    + targetDataSource + "): " + jpaBound + ". Configure a single one or specify transaction-manager-bean.");
        }
        return jpaBound.size() == 1 ? jpaBound.get(0) : null;
    }

    /**
     * 校验通过 {@code transaction-manager-bean} 显式指定的事务管理器类型及其与目标 {@link DataSource} 的绑定关系。
     */
    static PlatformTransactionManager verifyExplicit(String propertyPath,
                                                     String beanName,
                                                     PlatformTransactionManager tm,
                                                     DataSource targetDataSource) {
        if (JpaTransactionManagerSupport.isJta(tm)) {
            throw new IllegalStateException("Configured '" + propertyPath + ".transaction-manager-bean' ('"
                    + beanName + "') is a JTA transaction manager, which is not supported by Joya.");
        }
        if (tm instanceof ResourceTransactionManager) {
            if (!matchesResourceManager(tm, targetDataSource)) {
                throw new IllegalStateException("Configured '" + propertyPath + ".transaction-manager-bean' ('"
                        + beanName + "') does not manage the target DataSource.");
            }
            return tm;
        }
        if (JpaTransactionManagerSupport.isJpa(tm)) {
            if (!matchesJpaManager(tm, targetDataSource)) {
                throw new IllegalStateException("Configured '" + propertyPath + ".transaction-manager-bean' ('"
                        + beanName + "') is a JpaTransactionManager not bound to the target DataSource.");
            }
            return tm;
        }
        throw new IllegalStateException("Configured '" + propertyPath + ".transaction-manager-bean' ('"
                + beanName + "') of type " + tm.getClass().getName()
                + " cannot be verified against the target DataSource.");
    }

    private static boolean matchesResourceManager(PlatformTransactionManager tm, DataSource targetDataSource) {
        return tm instanceof ResourceTransactionManager rtm
                && SpringTxEngine.matchesDataSource(rtm.getResourceFactory(), targetDataSource);
    }

    private static boolean matchesJpaManager(PlatformTransactionManager tm, DataSource targetDataSource) {
        if (!JpaTransactionManagerSupport.isJpa(tm)) {
            return false;
        }
        DataSource jpaDataSource = JpaTransactionManagerSupport.dataSource(tm);
        return jpaDataSource != null && SpringTxEngine.matchesDataSource(jpaDataSource, targetDataSource);
    }
}
