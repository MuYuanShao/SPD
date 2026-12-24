ALTER TABLE purchase_demand
    ADD COLUMN approved_by BIGINT UNSIGNED NULL COMMENT '需求终审人',
    ADD COLUMN converted_qty DECIMAL(18,4) NOT NULL DEFAULT 0 COMMENT '累计已转订单数量';

UPDATE purchase_demand SET converted_qty=approved_quantity WHERE demand_status='ordered';

ALTER TABLE purchase_order
    ADD COLUMN receiving_warehouse_id BIGINT UNSIGNED NULL COMMENT '人工转单指定收货仓',
    ADD INDEX idx_po_receiving_warehouse(receiving_warehouse_id);

CREATE TABLE purchase_demand_conversion (
    demand_id BIGINT UNSIGNED NOT NULL COMMENT '已审批需求明细',
    purchase_order_id BIGINT UNSIGNED NOT NULL COMMENT '目标订单',
    quantity DECIMAL(18,4) NOT NULL COMMENT '本次转单数量',
    converted_by BIGINT UNSIGNED NOT NULL COMMENT '转单操作人',
    converted_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '转单时间',
    PRIMARY KEY (demand_id, purchase_order_id),
    KEY idx_conversion_order (purchase_order_id),
    CONSTRAINT fk_conversion_demand FOREIGN KEY (demand_id) REFERENCES purchase_demand(demand_id),
    CONSTRAINT fk_conversion_order FOREIGN KEY (purchase_order_id) REFERENCES purchase_order(purchase_order_id),
    CHECK (quantity > 0)
) ENGINE=InnoDB COMMENT='采购需求分批与合并转单来源';
