-- =====================================================================
-- 定数包目录计价：补齐本地库缺失的 V95 结构
-- ---------------------------------------------------------------------
-- 【背景 / 根因】
--   Flyway 历史显示 V95「quota package catalog pricing」已 success = 1，
--   但本地 MySQL 实际库结构里以下对象**全部缺失**：
--     product.catalog_price_version
--     quota_package_label.settlement_unit_price
--     quota_package_label.catalog_price_version
--     quota_package_label 索引 idx_quota_label_product_pricing
--     表 catalog_price_change
--     表 quota_package_price_change_item
--   也没有任何迁移会 DROP 它们，属于**库结构与 Flyway 历史不一致的漂移**。
--
--   直接后果：两个列表接口直接 500（不是空列表）：
--     GET /api/quota-packages/templates
--       -> Unknown column 'p.catalog_price_version' in 'field list'
--     GET /api/quota-packages/labels
--       -> Unknown column 'qpl.settlement_unit_price' in 'field list'
--
-- 【本迁移的作用】
--   把 V95 应当产生、但本地库缺失的结构**幂等地补回来**，
--   使后端既有查询语句无需改动即可正常执行。
--
-- 【幂等性】
--   全部用 information_schema 判定 + PREPARE 动态 DDL：
--   已存在则跳过，重复执行不报错。
--
-- 【幂等性】
--   全部用 information_schema 判定 + PREPARE 动态 DDL：
--   已存在则跳过，重复执行不报错。
-- =====================================================================

-- ---------------------------------------------------------------------
-- 1. product.catalog_price_version
-- ---------------------------------------------------------------------
SET @ddl := (
  SELECT IF(
    (SELECT COUNT(*) FROM information_schema.COLUMNS
      WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'product'
        AND COLUMN_NAME = 'catalog_price_version') > 0,
    'DO 0',
    'ALTER TABLE `product` ADD COLUMN `catalog_price_version` BIGINT NOT NULL DEFAULT 0 COMMENT ''目录价格版本'''
  )
);
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- ---------------------------------------------------------------------
-- 2. quota_package_label.settlement_unit_price / catalog_price_version
-- ---------------------------------------------------------------------
SET @ddl := (
  SELECT IF(
    (SELECT COUNT(*) FROM information_schema.COLUMNS
      WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'quota_package_label'
        AND COLUMN_NAME = 'settlement_unit_price') > 0,
    'DO 0',
    'ALTER TABLE `quota_package_label` ADD COLUMN `settlement_unit_price` DECIMAL(18,6) NULL COMMENT ''未结算套包当前基本单位计价；NULL保留来源成本计价'''
  )
);
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @ddl := (
  SELECT IF(
    (SELECT COUNT(*) FROM information_schema.COLUMNS
      WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'quota_package_label'
        AND COLUMN_NAME = 'catalog_price_version') > 0,
    'DO 0',
    'ALTER TABLE `quota_package_label` ADD COLUMN `catalog_price_version` BIGINT NULL COMMENT ''当前计价对应的目录价格版本'''
  )
);
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- ---------------------------------------------------------------------
-- 3. quota_package_label 复合索引
-- ---------------------------------------------------------------------
SET @ddl := (
  SELECT IF(
    (SELECT COUNT(*) FROM information_schema.STATISTICS
      WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'quota_package_label'
        AND INDEX_NAME = 'idx_quota_label_product_pricing') > 0,
    'DO 0',
    'ALTER TABLE `quota_package_label` ADD KEY `idx_quota_label_product_pricing` (`product_id`, `label_id`)'
  )
);
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- ---------------------------------------------------------------------
-- 4. catalog_price_change 表
-- ---------------------------------------------------------------------
SET @ddl := (
  SELECT IF(
    (SELECT COUNT(*) FROM information_schema.TABLES
      WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'catalog_price_change') > 0,
    'DO 0',
    'CREATE TABLE `catalog_price_change` (
      `change_id` BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
      `application_no` VARCHAR(64) NOT NULL COMMENT ''最终通过的目录审批单'',
      `product_id` BIGINT UNSIGNED NOT NULL,
      `price_version` BIGINT NOT NULL,
      `old_unit_price` DECIMAL(18,4) NOT NULL,
      `new_unit_price` DECIMAL(18,4) NOT NULL,
      `affected_packages` INT NOT NULL DEFAULT 0,
      `operator_id` BIGINT UNSIGNED NULL,
      `create_time` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
      PRIMARY KEY (`change_id`),
      UNIQUE KEY `uk_catalog_price_approval` (`application_no`),
      UNIQUE KEY `uk_catalog_product_price_version` (`product_id`, `price_version`)
    ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT=''目录最终审批调价记录'''
  )
);
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- ---------------------------------------------------------------------
-- 5. quota_package_price_change_item 表
-- ---------------------------------------------------------------------
SET @ddl := (
  SELECT IF(
    (SELECT COUNT(*) FROM information_schema.TABLES
      WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'quota_package_price_change_item') > 0,
    'DO 0',
    'CREATE TABLE `quota_package_price_change_item` (
      `item_id` BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
      `change_id` BIGINT UNSIGNED NOT NULL,
      `label_id` BIGINT UNSIGNED NOT NULL,
      `package_quantity` DECIMAL(18,4) NOT NULL,
      `old_unit_price` DECIMAL(18,6) NOT NULL,
      `new_unit_price` DECIMAL(18,6) NOT NULL,
      `old_amount` DECIMAL(18,4) NOT NULL,
      `new_amount` DECIMAL(18,4) NOT NULL,
      `difference_amount` DECIMAL(18,4) NOT NULL,
      `create_time` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
      PRIMARY KEY (`item_id`),
      UNIQUE KEY `uk_quota_package_price_change` (`change_id`, `label_id`),
      KEY `idx_quota_package_price_history` (`label_id`, `item_id`),
      CONSTRAINT `fk_quota_price_change` FOREIGN KEY (`change_id`) REFERENCES `catalog_price_change` (`change_id`)
    ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT=''套包计价调整明细；原始来源成本不变'''
  )
);
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
