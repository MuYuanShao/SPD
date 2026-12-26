ALTER TABLE putaway_allocation ADD COLUMN exception_reason VARCHAR(200) NULL;

INSERT INTO sys_permission(parent_id,perm_name,perm_code,perm_type,path,sort_order,status,deleted)
SELECT 0,'待上架特批拣货','warehouse-putaway:exception',2,NULL,296,1,0
WHERE NOT EXISTS(SELECT 1 FROM sys_permission WHERE perm_code='warehouse-putaway:exception');
