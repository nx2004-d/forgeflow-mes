-- One immutable receipt for each new budget, actual cost, correction or reversal.
-- Original actuals and their reversal fields continue to live in mes_ops_cost.
CREATE TABLE IF NOT EXISTS mes_ops_cost_operation (
    operation_id CHAR(36) NOT NULL PRIMARY KEY,
    workorder_id BIGINT NOT NULL,
    action_name VARCHAR(16) NOT NULL,
    request_hash CHAR(64) NOT NULL,
    scope_version CHAR(64) NOT NULL,
    execution_revision INT NULL,
    phase VARCHAR(12) NULL,
    sample_round INT NULL,
    previous_cost_id BIGINT NULL UNIQUE,
    note VARCHAR(255) NOT NULL,
    created_by BIGINT NOT NULL,
    created_at DATETIME NOT NULL,
    KEY idx_cost_operation_order(workorder_id,action_name),
    FOREIGN KEY(previous_cost_id) REFERENCES mes_ops_cost(id),
    CHECK (action_name IN ('costBudget','cost','voidCost')),
    CHECK ((action_name<>'voidCost' OR previous_cost_id IS NOT NULL)
       AND (action_name<>'costBudget' OR previous_cost_id IS NULL))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- A new version always represents the whole seven-item budget. NULL means unverified.
CREATE TABLE IF NOT EXISTS mes_ops_cost_budget (
    workorder_id BIGINT NOT NULL,
    version BIGINT NOT NULL,
    operation_id CHAR(36) NOT NULL UNIQUE,
    material_amount DECIMAL(18,2) NULL,
    labor_amount DECIMAL(18,2) NULL,
    machine_amount DECIMAL(18,2) NULL,
    outsource_amount DECIMAL(18,2) NULL,
    scrap_amount DECIMAL(18,2) NULL,
    rework_amount DECIMAL(18,2) NULL,
    other_amount DECIMAL(18,2) NULL,
    PRIMARY KEY(workorder_id,version),
    FOREIGN KEY(operation_id) REFERENCES mes_ops_cost_operation(operation_id),
    CHECK (version>0),
    CHECK (material_amount>=0 AND labor_amount>=0 AND machine_amount>=0
       AND outsource_amount>=0 AND scrap_amount>=0 AND rework_amount>=0 AND other_amount>=0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
