INSERT INTO sys_field_option (field_key, field_label, option_value, option_label, sort_order)
VALUES ('purchase_source', '采购来源', '临时采购', '临时采购', 10),
       ('purchase_source', '采购来源', '定数补货', '定数补货', 20),
       ('purchase_source', '采购来源', '科室申领', '科室申领', 30),
       ('purchase_source', '采购来源', '手工维护', '手工维护', 40)
ON DUPLICATE KEY UPDATE option_id = option_id;
