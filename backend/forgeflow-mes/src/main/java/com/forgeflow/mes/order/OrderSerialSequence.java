package com.forgeflow.mes.order;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** Shared by flow creation and legacy root workorders, always inside their save transaction. */
@Component
public class OrderSerialSequence {
    private final JdbcTemplate jdbc;
    public OrderSerialSequence(JdbcTemplate jdbc) { this.jdbc=jdbc; }
    public long next() {
        if(!TransactionSynchronizationManager.isActualTransactionActive()) throw new IllegalStateException("Serial allocation requires a transaction");
        Long current=jdbc.queryForObject("SELECT current_value FROM pro_workorder_serial_sequence WHERE sequence_key='ORDER' FOR UPDATE",Long.class);
        if(current==null || current<100000 || current==Long.MAX_VALUE) throw new IllegalStateException("Invalid order serial sequence");
        long candidate=current;
        do {
            if (candidate==Long.MAX_VALUE) throw new IllegalStateException("Order serial exhausted");
            candidate++;
        } while (Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM pro_workorder WHERE serial_no=?)",Boolean.class,candidate)));
        jdbc.update("UPDATE pro_workorder_serial_sequence SET current_value=? WHERE sequence_key='ORDER'",candidate);
        return candidate;
    }
    public void assign(Long orderId) {
        long serial=next();
        if(jdbc.update("UPDATE pro_workorder SET serial_no=?,serial_origin='NORMAL' WHERE workorder_id=? AND serial_no IS NULL",serial,orderId)!=1)
            throw new IllegalStateException("Order serial is immutable");
    }
}
