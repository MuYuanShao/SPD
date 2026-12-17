ALTER TABLE inventory_stocktaking
    ADD COLUMN dept_id BIGINT UNSIGNED NULL COMMENT '盘点科室ID，历史单据保留原名称',
    ADD INDEX idx_stocktaking_dept (dept_id);
