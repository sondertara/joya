package com.sondertara.joya.spring.autoconfigure;

import com.zaxxer.hikari.HikariDataSource;
import com.zaxxer.hikari.metrics.micrometer.MicrometerMetricsTrackerFactory;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.boot.actuate.autoconfigure.health.ConditionalOnEnabledHealthIndicator;
import org.springframework.boot.actuate.health.CompositeHealthContributor;
import org.springframework.boot.actuate.health.Health;
import org.springframework.boot.actuate.health.HealthContributor;
import org.springframework.boot.actuate.health.HealthIndicator;
import org.springframework.boot.actuate.jdbc.DataSourceHealthIndicator;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import javax.sql.DataSource;
import java.util.Map;

/**
 * Spring Boot 3 Actuator &amp; Micrometer 可选自动配置。
 */
@AutoConfiguration(
        after = JoyaAutoConfiguration.class,
        afterName = {
                "org.springframework.boot.actuate.autoconfigure.metrics.MetricsAutoConfiguration",
                "org.springframework.boot.actuate.autoconfigure.metrics.CompositeMeterRegistryAutoConfiguration"
        }
)
@ConditionalOnClass(JoyaClientRegistry.class)
@ConditionalOnBean(JoyaClientRegistry.class)
@ConditionalOnProperty(prefix = "joya", name = "enabled", havingValue = "true", matchIfMissing = true)
public class JoyaActuatorAutoConfiguration {

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass({
            HealthContributor.class,
            DataSourceHealthIndicator.class,
            ConditionalOnEnabledHealthIndicator.class
    })
    @ConditionalOnEnabledHealthIndicator("joya")
    static class HealthConfiguration {

        @Bean
        @ConditionalOnMissingBean(name = "joyaHealthContributor")
        public HealthContributor joyaHealthContributor(JoyaClientRegistry registry) {
            Map<String, DataSource> sidecars = registry.healthCheckDataSources();
            if (sidecars.isEmpty()) {
                return (HealthIndicator) () -> Health.up()
                        .withDetail("clients", registry.names())
                        .withDetail("sidecarDataSources", 0)
                        .build();
            }
            return CompositeHealthContributor.fromMap(sidecars, DataSourceHealthIndicator::new);
        }
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass({MeterRegistry.class, HikariDataSource.class, MicrometerMetricsTrackerFactory.class})
    @ConditionalOnBean(MeterRegistry.class)
    static class HikariMetricsConfiguration {

        @Bean
        @ConditionalOnMissingBean(name = "joyaHikariMetricsBinder")
        public SmartInitializingSingleton joyaHikariMetricsBinder(JoyaClientRegistry registry,
                                                                  MeterRegistry meterRegistry) {
            return () -> JoyaHikariMetricsSupport.bindHikariMetrics(registry, meterRegistry);
        }
    }
}
