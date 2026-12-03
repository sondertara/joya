package com.sondertara.joya.spring.autoconfigure;

import com.sondertara.joya.spring.autoconfigure.JoyaProperties.JoyaDataSourceProperties;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link DataSourceSpecResolver} 密封模型归类与冲突校验单元测试。
 */
class DataSourceSpecResolverTest {

    @Test
    void primaryWithDataSourceBeanAlwaysResolvesToBeanRefWithUnifiedStrictSemantics() {
        JoyaProperties props = new JoyaProperties();
        props.getPrimary().setUseSpring(false);
        props.getPrimary().setDataSourceBean("customPrimaryDs");
        props.getPrimary().setStrictTransactionBinding(true);

        List<DataSourceSpec> specs = DataSourceSpecResolver.resolveAndValidateAll(props, new MockEnvironment());
        assertEquals(1, specs.size());
        DataSourceSpec.BeanRef beanRef = assertInstanceOf(DataSourceSpec.BeanRef.class, specs.get(0));
        assertTrue(beanRef.primary());
        assertEquals("customPrimaryDs", beanRef.dataSourceBean());
        assertTrue(beanRef.strictTransactionBinding());
    }

    @Test
    void invalidCombinationsFailFastWithActionableMessages() {
        // 1. SpringPrimary 禁止 health-check=false
        JoyaProperties springHealthOff = new JoyaProperties();
        springHealthOff.getPrimary().setHealthCheck(false);
        IllegalStateException ex1 = assertThrows(IllegalStateException.class,
                () -> DataSourceSpecResolver.resolveAndValidateAll(springHealthOff, new MockEnvironment()));
        assertTrue(ex1.getMessage().contains("health-check=false"), ex1.getMessage());

        // 2. BeanRef 禁止叠加 health-check=false
        JoyaProperties beanRefHealthOff = new JoyaProperties();
        beanRefHealthOff.getPrimary().setDataSourceBean("dsBean");
        beanRefHealthOff.getPrimary().setHealthCheck(false);
        IllegalStateException ex2 = assertThrows(IllegalStateException.class,
                () -> DataSourceSpecResolver.resolveAndValidateAll(beanRefHealthOff, new MockEnvironment()));
        assertTrue(ex2.getMessage().contains("health-check"), ex2.getMessage());

        // 3. SelfManaged 禁止搭配 transaction-manager-bean
        JoyaProperties selfWithTmBean = new JoyaProperties();
        selfWithTmBean.getPrimary().setUseSpring(false);
        selfWithTmBean.getPrimary().setUrl("jdbc:h2:mem:self_tm");
        selfWithTmBean.getPrimary().setTransactionManagerBean("txManager");
        IllegalStateException ex3 = assertThrows(IllegalStateException.class,
                () -> DataSourceSpecResolver.resolveAndValidateAll(selfWithTmBean, new MockEnvironment()));
        assertTrue(ex3.getMessage().contains("transaction-manager-bean"), ex3.getMessage());

        // 4. 重名扩展数据源快速失败
        JoyaProperties dupNames = new JoyaProperties();
        JoyaDataSourceProperties ds1 = new JoyaDataSourceProperties();
        ds1.setName("order");
        ds1.setUrl("jdbc:h2:mem:o1");
        JoyaDataSourceProperties ds2 = new JoyaDataSourceProperties();
        ds2.setName("order");
        ds2.setUrl("jdbc:h2:mem:o2");
        dupNames.setDatasources(List.of(ds1, ds2));
        IllegalArgumentException ex4 = assertThrows(IllegalArgumentException.class,
                () -> DataSourceSpecResolver.resolveAndValidateAll(dupNames, new MockEnvironment()));
        assertTrue(ex4.getMessage().contains("Duplicate Joya datasource name 'order'"), ex4.getMessage());

        // 5. BeanRef 禁止叠加 pool-properties
        JoyaProperties beanRefWithPoolProps = new JoyaProperties();
        beanRefWithPoolProps.getPrimary().setDataSourceBean("dsBean");
        beanRefWithPoolProps.getPrimary().setPoolProperties(Map.of("maximum-pool-size", 8));
        IllegalStateException ex5 = assertThrows(IllegalStateException.class,
                () -> DataSourceSpecResolver.resolveAndValidateAll(beanRefWithPoolProps, new MockEnvironment()));
        assertTrue(ex5.getMessage().contains(".pool-properties"), ex5.getMessage());
    }
}
