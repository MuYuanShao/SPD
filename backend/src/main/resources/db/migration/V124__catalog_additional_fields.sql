ALTER TABLE pending_product_application
  ADD COLUMN additional_fields JSON NULL COMMENT '本次申请的商品扩展字段';

ALTER TABLE product
  ADD COLUMN additional_fields JSON NULL COMMENT '审核通过的商品扩展字段';
