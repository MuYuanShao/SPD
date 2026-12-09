ALTER TABLE product
  ADD COLUMN alias_name VARCHAR(150) NULL COMMENT '商品别名' AFTER generic_name;

ALTER TABLE pending_product_application
  ADD COLUMN generic_name VARCHAR(100) NULL COMMENT '商品通用名' AFTER product_name,
  ADD COLUMN alias_name VARCHAR(150) NULL COMMENT '商品别名' AFTER generic_name;
