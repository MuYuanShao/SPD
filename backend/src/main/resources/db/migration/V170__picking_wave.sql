ALTER TABLE department_requisition_item
  ADD COLUMN shortage_task_id BIGINT UNSIGNED NULL UNIQUE,
  ADD COLUMN wave_no VARCHAR(50) NULL,
  ADD COLUMN wave_owner BIGINT UNSIGNED NULL,
  ADD INDEX idx_wave_owner(wave_no,wave_owner);
ALTER TABLE shortage_replenishment_task ADD COLUMN binding_required TINYINT NOT NULL DEFAULT 0;
