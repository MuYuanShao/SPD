-- 历史批次没有期初凭证，保持未标记，不能根据时间或余额推断。
ALTER TABLE receiving_order ADD COLUMN initial_stock TINYINT NOT NULL DEFAULT 0 COMMENT '期初入库';
ALTER TABLE inventory_batch ADD COLUMN initial_stock TINYINT NOT NULL DEFAULT 0 COMMENT '继承收货单期初标记';
ALTER TABLE inventory_stocktaking_item ADD COLUMN initial_qty DECIMAL(18,4) NULL COMMENT '建单时范围内期初数量，历史未知为空';

CREATE TABLE stocktaking_create_request (
    operator_id BIGINT UNSIGNED NOT NULL,
    request_key VARCHAR(80) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    request_scope VARCHAR(255) NOT NULL,
    stocktaking_no VARCHAR(50) NULL,
    row_count INT NULL,
    PRIMARY KEY (operator_id, request_key)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
