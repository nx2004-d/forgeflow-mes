-- 20261230_01_operations_insights.sql
-- Extra planning facts only. Keep all existing bookings and product dispositions.
CREATE TABLE IF NOT EXISTS mes_ops_person (
    resource_id BIGINT NOT NULL PRIMARY KEY,
    user_id BIGINT NOT NULL UNIQUE,
    FOREIGN KEY(resource_id) REFERENCES mes_ops_resource(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS mes_ops_booking_scope (
    booking_id BIGINT NOT NULL PRIMARY KEY,
    person_resource_id BIGINT NULL,
    revision INT NULL,
    phase VARCHAR(12) NULL,
    sample_round INT NULL,
    flow_version BIGINT NOT NULL,
    KEY idx_ops_person_booking(person_resource_id,booking_id),
    FOREIGN KEY(booking_id) REFERENCES mes_ops_booking(id),
    FOREIGN KEY(person_resource_id) REFERENCES mes_ops_person(resource_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- The latest confirmed range covering a day wins. Zero explicitly closes a holiday.
CREATE TABLE IF NOT EXISTS mes_ops_calendar (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    resource_id BIGINT NOT NULL,
    first_day DATE NOT NULL,
    last_day DATE NOT NULL,
    minutes_available INT NOT NULL,
    note VARCHAR(255) NOT NULL,
    created_by BIGINT NOT NULL,
    created_at DATETIME NOT NULL,
    operation_id CHAR(36) NOT NULL UNIQUE,
    request_hash CHAR(64) NOT NULL,
    KEY idx_ops_calendar(resource_id,last_day,first_day),
    FOREIGN KEY(resource_id) REFERENCES mes_ops_resource(id),
    CHECK (first_day<=last_day AND minutes_available BETWEEN 0 AND 1440)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- An append-only ETA never replaces an original return commitment.
CREATE TABLE IF NOT EXISTS mes_ops_return_plan (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    workorder_id BIGINT NOT NULL,
    origin VARCHAR(12) NOT NULL,
    source_id BIGINT NOT NULL,
    attempt_no INT NOT NULL,
    expected_at DATETIME NOT NULL,
    note VARCHAR(255) NOT NULL,
    created_by BIGINT NOT NULL,
    created_at DATETIME NOT NULL,
    operation_id CHAR(36) NOT NULL UNIQUE,
    request_hash CHAR(64) NOT NULL,
    KEY idx_ops_eta(workorder_id,origin,source_id,attempt_no,id),
    FOREIGN KEY(workorder_id) REFERENCES pro_workorder(workorder_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- Only unresolved discrepancies can be apportioned. Actual production facts stay immutable.
CREATE TABLE IF NOT EXISTS mes_ops_batch_review (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    workorder_id BIGINT NOT NULL,
    origin VARCHAR(12) NOT NULL,
    source_id BIGINT NOT NULL,
    attempt_no INT NOT NULL,
    supplier_qty BIGINT NOT NULL,
    transport_qty BIGINT NOT NULL,
    internal_qty BIGINT NOT NULL,
    unresolved_qty BIGINT NOT NULL,
    note VARCHAR(255) NOT NULL,
    created_by BIGINT NOT NULL,
    created_at DATETIME NOT NULL,
    operation_id CHAR(36) NOT NULL UNIQUE,
    request_hash CHAR(64) NOT NULL,
    KEY idx_ops_review(workorder_id,origin,source_id,attempt_no,id),
    FOREIGN KEY(workorder_id) REFERENCES pro_workorder(workorder_id),
    CHECK (supplier_qty>=0 AND transport_qty>=0 AND internal_qty>=0 AND supplier_qty+transport_qty+internal_qty<=unresolved_qty)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
