-- Preserve custom field sets and historical combined spec_model values.
UPDATE sys_validation_rule
SET rule_fields='product_name,specification,model,manufacturer_name,supplier_name,registration_no',
    remark='商品名称、规格、型号、生产厂家、供应商、注册证号联合查重'
WHERE rule_code='pending_product_duplicate'
  AND rule_fields='product_name,spec_model,manufacturer_name,supplier_name,registration_no';

INSERT INTO system_config(config_type,scope_type,scope_id,config_key,config_value,effective_mode,risk_level)
VALUES ('parameter','global','default','stock.loss_owners',JSON_OBJECT(),'realtime','high'),
       ('parameter','global','default','billing.block_conflicts',JSON_ARRAY(),'realtime','high'),
       ('parameter','global','default','quality.freeze_rules',JSON_OBJECT(),'realtime','high')
ON DUPLICATE KEY UPDATE config_id=config_id;

CREATE TABLE billing_conflict_kind (
 charge_no VARCHAR(64) NOT NULL,
 kind VARCHAR(32) NOT NULL,
 occurrences INT UNSIGNED NOT NULL DEFAULT 1,
 reviewed_count INT UNSIGNED NOT NULL DEFAULT 0,
 PRIMARY KEY(charge_no,kind)
) ENGINE=InnoDB;
INSERT INTO billing_conflict_kind(charge_no,kind) SELECT charge_no,'legacy' FROM billing_receipt_conflict;
