ALTER TABLE quota_packing_task ADD COLUMN planning_source VARCHAR(24) NOT NULL DEFAULT 'manual',
    ADD INDEX ix_pack_pending (warehouse_id,template_id,status);
CREATE TABLE quota_finished_safety (
    warehouse_id BIGINT UNSIGNED NOT NULL,
    template_id BIGINT UNSIGNED NOT NULL,
    minimum_packages INT UNSIGNED NOT NULL,
    target_packages INT UNSIGNED NOT NULL,
    PRIMARY KEY(warehouse_id,template_id),
    CHECK(target_packages >= minimum_packages)
);
