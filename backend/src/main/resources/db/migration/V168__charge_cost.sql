CREATE TABLE charge_cost_rule (
 scenario VARCHAR(20) PRIMARY KEY,
 basis VARCHAR(16) NOT NULL,
 CHECK (basis IN ('actual','patient','ordering','executing'))
);
INSERT INTO charge_cost_rule VALUES ('surgery','actual'),('routine','actual');
ALTER TABLE high_value_charge
 ADD patient_dept VARCHAR(120),
 ADD ordering_dept VARCHAR(120),
 ADD executing_dept VARCHAR(120),
 ADD actual_dept VARCHAR(120),
 ADD cost_dept VARCHAR(120),
 ADD cost_basis VARCHAR(16),
 ADD deduction_warehouse_id BIGINT UNSIGNED,
 ADD FOREIGN KEY (deduction_warehouse_id) REFERENCES warehouse(warehouse_id);
