ALTER TABLE inventory_instance_loss
 ADD COLUMN responsibility VARCHAR(20) NULL COMMENT '历史记录未定责，新增医院、科室或供应商',
 ADD CONSTRAINT ck_instance_loss_owner CHECK (responsibility IN ('hospital','department','supplier'));
