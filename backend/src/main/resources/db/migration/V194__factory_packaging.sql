CREATE TABLE factory_pack_version (
 version_id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT PRIMARY KEY,
 product_id BIGINT UNSIGNED NOT NULL,
 dept_id BIGINT UNSIGNED NULL,
 scope_id BIGINT UNSIGNED GENERATED ALWAYS AS (IFNULL(dept_id,0)) STORED,
 version_no INT UNSIGNED NOT NULL,
 active TINYINT NOT NULL DEFAULT 1,
 active_key TINYINT GENERATED ALWAYS AS (IF(active=1,1,NULL)) STORED,
 allow_partial TINYINT NOT NULL,
 unit VARCHAR(64) NOT NULL,
 unit_price DECIMAL(20,6) NOT NULL,
 reason VARCHAR(300) NOT NULL,
 created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
 UNIQUE KEY uq_factory_version(product_id,scope_id,version_no),
 UNIQUE KEY uq_factory_current(product_id,scope_id,active_key),
 FOREIGN KEY (product_id) REFERENCES product(product_id),
 FOREIGN KEY (dept_id) REFERENCES sys_dept(dept_id)
) ENGINE=InnoDB;
CREATE TABLE factory_pack_level (
 level_id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT PRIMARY KEY,
 version_id BIGINT UNSIGNED NOT NULL,
 ordinal_no INT NOT NULL, unit VARCHAR(64) NOT NULL,
 factor INT NOT NULL, base_qty BIGINT NOT NULL,
 UNIQUE KEY uq_factory_level(version_id,ordinal_no),
 FOREIGN KEY (version_id) REFERENCES factory_pack_version(version_id),
 CHECK(factor>0 AND base_qty>0)
) ENGINE=InnoDB;
CREATE TABLE factory_pack_code_owner (
 barcode VARCHAR(128) COLLATE utf8mb4_bin PRIMARY KEY,
 product_id BIGINT UNSIGNED NOT NULL,
 FOREIGN KEY (product_id) REFERENCES product(product_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE factory_pack_code (
 level_id BIGINT UNSIGNED NOT NULL,
 barcode VARCHAR(128) COLLATE utf8mb4_bin NOT NULL,
 PRIMARY KEY(level_id,barcode),
 FOREIGN KEY (barcode) REFERENCES factory_pack_code_owner(barcode),
 FOREIGN KEY (level_id) REFERENCES factory_pack_level(level_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
ALTER TABLE department_requisition_item
 ADD COLUMN factory_level_id BIGINT UNSIGNED NULL,
 ADD COLUMN factory_barcode VARCHAR(128) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NULL,
 ADD CONSTRAINT fk_req_factory_code FOREIGN KEY (factory_level_id,factory_barcode) REFERENCES factory_pack_code(level_id,barcode);
