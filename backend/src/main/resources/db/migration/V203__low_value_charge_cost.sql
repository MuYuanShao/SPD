INSERT INTO charge_cost_rule(scenario,basis) VALUES ('low_value','actual');
ALTER TABLE low_value_his_binding
 ADD cost_basis VARCHAR(16),
 ADD cost_dept_id BIGINT UNSIGNED,
 ADD cost_dept VARCHAR(120),
 ADD INDEX idx_low_pending_cost(cost_dept_id,refunded_at,cost_basis),
 ADD FOREIGN KEY(cost_dept_id) REFERENCES sys_dept(dept_id);
