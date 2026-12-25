CREATE TABLE low_value_his_binding (
 charge_detail_id BIGINT UNSIGNED PRIMARY KEY,
 consumption_item_id BIGINT UNSIGNED NOT NULL UNIQUE,
 bound_by BIGINT UNSIGNED NOT NULL,
 bound_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
 refunded_at DATETIME(6),
 FOREIGN KEY(charge_detail_id) REFERENCES his_charge_detail(charge_detail_id),
 FOREIGN KEY(consumption_item_id) REFERENCES department_consumption_item(item_id)
);
