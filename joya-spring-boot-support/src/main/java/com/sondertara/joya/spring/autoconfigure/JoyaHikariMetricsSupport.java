package com.sondertara.joya.spring.autoconfigure;

import com.sondertara.joya.core.kernel.support.Internal;
import com.zaxxer.hikari.HikariDataSource;
import com.zaxxer.hikari.metrics.micrometer.MicrometerMetricsTrackerFactory;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.sql.DataSource;
import java.util.Map;

/**
 * 可选 HikariCP + Micrometer 指标绑定辅助器（供 Boot 3 / Boot 4 Actuator 自动配置共用；非 HikariCP 连接池自动跳过）。
 */
@Internal
public final class JoyaHikariMetricsSupport {

    private static final Logger log = LoggerFactory.getLogger(JoyaHikariMetricsSupport.class);

    private JoyaHikariMetricsSupport() {
    }

    public static void bindHikariMetrics(JoyaClientRegistry registry, MeterRegistry meterRegistry) {
        Map<String, DataSource> sidecars = registry.sidecarDataSources();
        if (sidecars.isEmpty()) {
            return;
        }
        MicrometerMetricsTrackerFactory factory = new MicrometerMetricsTrackerFactory(meterRegistry);
        for (Map.Entry<String, DataSource> entry : sidecars.entrySet()) {
            DataSource ds = entry.getValue();
            if (!(ds instanceof HikariDataSource hikari)) {
                continue;
            }
            if (hikari.getMetricsTrackerFactory() != null || hikari.getMetricRegistry() != null) {
                continue;
            }
            if (!hikari.isRunning()) {
                String currentPoolName = hikari.getPoolName();
                if (currentPoolName == null || currentPoolName.isBlank()
                        || currentPoolName.startsWith("HikariPool-")) {
                    hikari.setPoolName("joya-" + entry.getKey());
                }
            }
            try {
                hikari.setMetricsTrackerFactory(factory);
            } catch (IllegalStateException ex) {
                log.warn("Unable to bind Micrometer metrics onto HikariDataSource '{}': {}",
                        entry.getKey(), ex.getMessage());
            }
        }
    }
}
