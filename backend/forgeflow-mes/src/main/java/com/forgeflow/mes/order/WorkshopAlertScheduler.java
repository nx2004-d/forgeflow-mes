package com.forgeflow.mes.order;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@EnableScheduling
@ConditionalOnProperty(prefix="forgeflow.flow.alerts",name="enabled",matchIfMissing=true)
public class WorkshopAlertScheduler {
    private final WorkshopAlertService service;
    public WorkshopAlertScheduler(WorkshopAlertService service) {this.service=service;}

    @Scheduled(initialDelayString="${forgeflow.flow.alerts.scan-ms:60000}",fixedDelayString="${forgeflow.flow.alerts.scan-ms:60000}")
    public void scan() {service.scan(null);}
}
