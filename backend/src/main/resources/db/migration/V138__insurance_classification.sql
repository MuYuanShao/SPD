CREATE TABLE insurance_dictionary_batch (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    source_name VARCHAR(200) NOT NULL,
    maintained_on DATE NOT NULL,
    file_hash CHAR(64) NOT NULL,
    base_id BIGINT NOT NULL,
    imported_by VARCHAR(128) NOT NULL,
    imported_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    duplicates INT NOT NULL,
    conflicts INT NOT NULL,
    reference_only TINYINT NOT NULL,
    published_at DATETIME NULL,
    published_by VARCHAR(128) NULL,
    UNIQUE KEY uk_insurance_import (file_hash, base_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE insurance_dictionary_current (
    singleton TINYINT PRIMARY KEY,
    batch_id BIGINT NOT NULL
) ENGINE=InnoDB;
INSERT INTO insurance_dictionary_current VALUES (1, 0);

CREATE TABLE insurance_dictionary_entry (
    batch_id BIGINT NOT NULL,
    insuranceClassCode VARCHAR(15) NOT NULL,
    insuranceCategoryCode VARCHAR(7) NOT NULL,
    insuranceCategory1 VARCHAR(120) NOT NULL,
    insuranceCategory2 VARCHAR(120) NOT NULL,
    insuranceCategory3 VARCHAR(120) NOT NULL,
    insuranceGenericCode VARCHAR(3) NOT NULL,
    insuranceGenericName VARCHAR(120) NOT NULL,
    insuranceMaterialCode VARCHAR(2) NOT NULL,
    insuranceMaterial VARCHAR(120) NOT NULL,
    insuranceSpecCode VARCHAR(3) NOT NULL,
    insuranceSpec VARCHAR(500) NOT NULL,
    enabled TINYINT NOT NULL,
    change_kind VARCHAR(20) NOT NULL,
    PRIMARY KEY (batch_id, insuranceClassCode),
    KEY idx_insurance_diff (batch_id, change_kind, insuranceClassCode),
    CONSTRAINT fk_insurance_batch FOREIGN KEY (batch_id) REFERENCES insurance_dictionary_batch(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;
