-- 拣配预占与部分签收：一级库 available→locked，签收时正式出库，未签部分释放回一级库。
CREATE TABLE `spd_delivery_reservation` (
    `reservation_id` BIGINT UNSIGNED NOT NULL AUTO_INCREMENT PRIMARY KEY,
    `delivery_id` BIGINT UNSIGNED NOT NULL,
    `warehouse_id` BIGINT UNSIGNED NOT NULL,
    `product_id` BIGINT UNSIGNED NOT NULL,
    `batch_id` BIGINT UNSIGNED NOT NULL,
    `balance_id` BIGINT UNSIGNED NOT NULL,
    `trace_code_id` BIGINT UNSIGNED NULL COMMENT '高值唯一码预占',
    `quantity` DECIMAL(18,4) NOT NULL COMMENT '预占数量',
    `status` VARCHAR(16) NOT NULL DEFAULT 'reserved' COMMENT 'reserved/signed/released',
    `created_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    `signed_at` DATETIME NULL,
    KEY `idx_delivery_reservation_delivery` (`delivery_id`, `status`),
    KEY `idx_delivery_reservation_balance` (`balance_id`),
    KEY `idx_delivery_reservation_trace` (`trace_code_id`),
    CONSTRAINT `ck_delivery_reservation_qty` CHECK (`quantity` > 0 AND `quantity` = TRUNCATE(`quantity`, 0))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='配送拣配预占';

ALTER TABLE `spd_delivery_order`
  ADD COLUMN `signed_quantity` DECIMAL(18,4) NULL COMMENT '实际签收数量',
  ADD COLUMN `request_key` VARCHAR(64) NULL COMMENT '拣配请求幂等键',
  ADD UNIQUE KEY `uk_delivery_request_key` (`request_key`);

ALTER TABLE `spd_delivery_package_binding`
  ADD COLUMN `returned` TINYINT NOT NULL DEFAULT 0 COMMENT '部分签收退回标记';
