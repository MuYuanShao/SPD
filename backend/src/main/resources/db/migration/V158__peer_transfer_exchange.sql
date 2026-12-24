CREATE TABLE peer_transfer (
    transfer_id BIGINT UNSIGNED AUTO_INCREMENT PRIMARY KEY,
    request_key VARCHAR(64) NOT NULL UNIQUE,
    kind VARCHAR(16) NOT NULL,
    source_id BIGINT UNSIGNED NOT NULL,
    target_id BIGINT UNSIGNED NOT NULL,
    product_id BIGINT UNSIGNED NOT NULL,
    quantity DECIMAL(18,4) NOT NULL,
    trace_code_id BIGINT UNSIGNED NULL,
    operator_id BIGINT UNSIGNED NOT NULL,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    INDEX idx_peer_target(target_id,product_id),
    FOREIGN KEY (trace_code_id) REFERENCES udi_trace_code(trace_code_id),
    CHECK (kind IN ('loan','transfer') AND quantity>0 AND source_id<>target_id)
) ENGINE=InnoDB;

CREATE TABLE free_exchange (
    exchange_id BIGINT UNSIGNED AUTO_INCREMENT PRIMARY KEY,
    request_key VARCHAR(64) NOT NULL UNIQUE,
    warehouse_id BIGINT UNSIGNED NOT NULL,
    original_batch_id BIGINT UNSIGNED NOT NULL,
    replacement_batch_id BIGINT UNSIGNED NOT NULL UNIQUE,
    original_item_id BIGINT UNSIGNED NULL,
    quantity DECIMAL(18,4) NOT NULL,
    operator_id BIGINT UNSIGNED NOT NULL,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    FOREIGN KEY (original_item_id) REFERENCES settlement_bill_item(item_id),
    FOREIGN KEY (original_batch_id) REFERENCES inventory_batch(batch_id),
    FOREIGN KEY (replacement_batch_id) REFERENCES inventory_batch(batch_id),
    CHECK (quantity>0)
) ENGINE=InnoDB;

-- 仅在科室实际消耗时处理借入的未结算散货。二级转三级及已签收结算份额无需出单。
CREATE VIEW peer_consumption_share AS
SELECT ci.item_id,issue.settled_qty paid
  FROM department_consumption_item ci
  JOIN department_consumption dc ON dc.consumption_id=ci.consumption_id
  JOIN loose_settled_issue issue ON issue.event_id=ci.inventory_issue_event_id
  JOIN inventory_batch ib ON ib.batch_id=ci.batch_id
 WHERE ci.tertiary_warehouse_id IS NULL AND ci.trace_code_id IS NULL
   AND ib.ownership_type='consignment'
   AND EXISTS (SELECT 1 FROM inventory_event e
                WHERE e.source_biz_type='peer_transfer' AND e.event_type='warehouse_transfer_in'
                  AND e.warehouse_id=dc.warehouse_id AND e.batch_id=ci.batch_id AND e.event_id<issue.event_id);
