-- =====================================================================
-- 打印模板：允许同一模板类型下存在多条模板
-- ---------------------------------------------------------------------
-- 【背景 / 根因】
--   print_template 最初建表时只有 UNIQUE KEY uk_print_template_type (template_type)，
--   即「一个模板类型只能有一条模板」。表结构里虽然有 template_code 字段，
--   但该唯一键让 template_code 形同虚设 —— 同一类型（如 quota_label 定数包标签）
--   无法保存第二套模板，「打印模板调整」页面也就无法新建模板。
--
-- 【本迁移的作用】
--   把唯一键从 uk_print_template_type (template_type) 换成
--   uk_print_template_type_code (template_type, template_code)，
--   使「同一类型 + 不同模板编码」可以共存，「新建模板」功能得以落地。
--
-- 【幂等性】
--   全部用 information_schema 判定 + PREPARE 动态 DDL：
--     1. 若 uk_print_template_type_code 已存在 → 跳过（不重复添加）；
--     2. 若 uk_print_template_type 仍存在 → 删除；
--     3. 再补建 uk_print_template_type_code（若上面已存在则跳过）。
--   重复执行不报错，缺任何一个索引都能补齐。
--
-- 【数据安全性】
--   仅调整索引，不改动任何业务数据。
--   注意：uk_print_template_type 存在期间，同一 template_type 下若已有重复
--   template_code 的历史数据，删除旧唯一键不会失败，但新增复合唯一键会失败。
--   正常路径下旧唯一键已保证每种类型只有一行，不会产生重复编码。
-- =====================================================================

-- ---------------------------------------------------------------------
-- 1. 复合唯一键已存在则跳过添加
-- ---------------------------------------------------------------------
SET @ddl := (
  SELECT IF(
    (SELECT COUNT(*) FROM information_schema.STATISTICS
      WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'print_template'
        AND INDEX_NAME = 'uk_print_template_type_code') > 0,
    'DO 0',
    'ALTER TABLE `print_template` ADD UNIQUE KEY `uk_print_template_type_code` (`template_type`, `template_code`)'
  )
);
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- ---------------------------------------------------------------------
-- 2. 删除旧的「类型唯一」键（已存在复合唯一键后它不再需要）
-- ---------------------------------------------------------------------
SET @ddl := (
  SELECT IF(
    (SELECT COUNT(*) FROM information_schema.STATISTICS
      WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'print_template'
        AND INDEX_NAME = 'uk_print_template_type') > 0,
    'ALTER TABLE `print_template` DROP INDEX `uk_print_template_type`',
    'DO 0'
  )
);
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- ---------------------------------------------------------------------
-- 3. 兜底：若上一步因旧键不存在而跳过，且复合唯一键仍缺失则补建
-- ---------------------------------------------------------------------
SET @ddl := (
  SELECT IF(
    (SELECT COUNT(*) FROM information_schema.STATISTICS
      WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'print_template'
        AND INDEX_NAME = 'uk_print_template_type_code') > 0,
    'DO 0',
    'ALTER TABLE `print_template` ADD UNIQUE KEY `uk_print_template_type_code` (`template_type`, `template_code`)'
  )
);
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
