package com.forgeflow.mes.badge;

import com.forgeflow.mes.badge.mapper.BadgeOrderFlowMapper;
import com.forgeflow.mes.badge.service.BadgeOrderFlowService;
import com.forgeflow.mes.badge.service.BadgeFlowActionService;
import com.forgeflow.mes.order.CoatingService;
import com.forgeflow.mes.order.OrderAccess;
import com.forgeflow.mes.order.routing.RoutePlanService;
import com.forgeflow.mes.order.StagePhotoService;
import com.forgeflow.mes.order.batch.BatchEvidenceStore;
import com.forgeflow.system.strategy.AutoCodeUtil;
import org.junit.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.beans.factory.config.PropertyPlaceholderConfigurer;
import org.springframework.core.env.MapPropertySource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.test.util.ReflectionTestUtils;
import java.util.HashMap;
import java.util.Map;
import static org.junit.Assert.*;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;

public class BadgeFlowConfigurationTest {
    @Test public void environmentSurvivesLegacyReportPlaceholderConfigurer() {
        check(true);
    }
    @Test public void absentFeatureFlagRemainsDisabled() {
        check(false);
    }
    private void check(boolean configured) {
        try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()) {
            Map<String,Object> values = new HashMap<>();
            if (configured) {
                values.put("forgeflow.flow.enabled", "true");
                values.put("forgeflow.flow.scan-base-url", "https://isolated.example.test");
            }
            context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("test", values));
            // UReport registers this legacy configurer, which does not read Boot's Environment.
            PropertyPlaceholderConfigurer legacy = new PropertyPlaceholderConfigurer();
            legacy.setIgnoreUnresolvablePlaceholders(true);
            context.addBeanFactoryPostProcessor(legacy);
            JdbcTemplate jdbc = new JdbcTemplate();
            context.getBeanFactory().registerSingleton("mapper", new BadgeOrderFlowMapper(jdbc));
            context.getBeanFactory().registerSingleton("codes", new AutoCodeUtil());
            context.getBeanFactory().registerSingleton("transactions", new DataSourceTransactionManager());
            context.getBeanFactory().registerSingleton("jdbc", jdbc);
            context.register(BadgeOrderFlowService.class, BadgeFlowActionService.class, CoatingService.class,
                    StagePhotoService.class, OrderAccess.class, RoutePlanService.class, BatchEvidenceStore.class);
            context.refresh();
            assertEquals(configured, ReflectionTestUtils.getField(context.getBean(BadgeOrderFlowService.class), "enabled"));
            assertEquals(configured, ReflectionTestUtils.getField(context.getBean(BadgeFlowActionService.class), "enabled"));
            assertEquals(configured ? "https://isolated.example.test" : "",
                    ReflectionTestUtils.getField(context.getBean(BadgeOrderFlowService.class), "scanBaseUrl"));
        }
    }
}
