-- 医院目录与待审批目录的最小采购量、中包装数量、采购包装数量必须为正整数。
-- 历史空值/零值归一为 1（与代码默认值一致），随后以 NOT NULL 与 CHECK 保证任何写入路径无法落零或负数。

UPDATE `product` SET `min_purchase_qty` = 1 WHERE `min_purchase_qty` IS NULL OR `min_purchase_qty` <= 0;
UPDATE `product` SET `conversion_rate` = 1 WHERE `conversion_rate` IS NULL OR `conversion_rate` <= 0;
UPDATE `product` SET `purchase_package_qty` = 1 WHERE `purchase_package_qty` IS NULL OR `purchase_package_qty` <= 0;

UPDATE `pending_product_application` SET `min_purchase_qty` = 1 WHERE `min_purchase_qty` IS NULL OR `min_purchase_qty` <= 0;
UPDATE `pending_product_application` SET `conversion_rate` = 1 WHERE `conversion_rate` IS NULL OR `conversion_rate` <= 0;
UPDATE `pending_product_application` SET `purchase_package_qty` = 1 WHERE `purchase_package_qty` IS NULL OR `purchase_package_qty` <= 0;

ALTER TABLE `product`
  MODIFY COLUMN `purchase_package_qty` DECIMAL(18,3) NOT NULL DEFAULT 1 COMMENT '采购包装数量';

ALTER TABLE `pending_product_application`
  MODIFY COLUMN `purchase_package_qty` DECIMAL(18,3) NOT NULL DEFAULT 1 COMMENT '采购包装数量';

ALTER TABLE `pending_product_application`
  MODIFY COLUMN `min_purchase_qty` DECIMAL(18,4) NOT NULL DEFAULT 1 COMMENT '最小采购量',
  MODIFY COLUMN `conversion_rate` DECIMAL(18,6) NOT NULL DEFAULT 1 COMMENT '中包装数量';

ALTER TABLE `product`
  ADD CONSTRAINT `ck_product_positive_purchase_quantities`
  CHECK (`min_purchase_qty` > 0 AND `conversion_rate` > 0 AND `purchase_package_qty` > 0);

ALTER TABLE `pending_product_application`
  ADD CONSTRAINT `ck_pending_product_positive_purchase_quantities`
  CHECK (`min_purchase_qty` > 0 AND `conversion_rate` > 0 AND `purchase_package_qty` > 0);
