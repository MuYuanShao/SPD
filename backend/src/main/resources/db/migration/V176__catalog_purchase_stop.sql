ALTER TABLE product
    ADD COLUMN purchase_stopped_at DATETIME(6) NULL COMMENT '院内停采时间，非空时禁止新采购',
    ADD COLUMN purchase_stopped_by BIGINT UNSIGNED NULL COMMENT '停采操作人',
    ADD INDEX ix_purchase_stop (deleted, status, purchase_stopped_at);
