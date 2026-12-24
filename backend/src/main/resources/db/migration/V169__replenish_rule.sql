CREATE TABLE replenish_rule (
  dept_id BIGINT UNSIGNED NOT NULL, warehouse_id BIGINT UNSIGNED NOT NULL, product_id BIGINT UNSIGNED NOT NULL,
  method VARCHAR(20) NOT NULL, confirmation VARCHAR(16) NOT NULL,
  fixed_qty INT UNSIGNED NOT NULL DEFAULT 0, interval_days INT UNSIGNED NOT NULL DEFAULT 0,
  last_generated DATE NULL,
  PRIMARY KEY(dept_id,warehouse_id,product_id)
) ENGINE=InnoDB;
ALTER TABLE shortage_replenishment_task
  ADD COLUMN target_dept_id BIGINT UNSIGNED NULL,
  ADD COLUMN rule_method VARCHAR(20) NULL,
  ADD COLUMN confirmed_by BIGINT UNSIGNED NULL,
  ADD COLUMN confirmed_at DATETIME NULL,
  ADD INDEX idx_replenish_target_open (target_dept_id,target_warehouse_id,product_id,status);
