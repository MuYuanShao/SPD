-- Receiving, packing and settlement resolve batches by receiving line.
CREATE INDEX ix_batch_receiving_item ON inventory_batch(receiving_item_id);
CREATE INDEX ix_safety_template ON quota_finished_safety(template_id);

ALTER TABLE billing_conflict_kind
    ADD CONSTRAINT chk_billing_kind_counts CHECK (occurrences > 0 AND reviewed_count <= occurrences);

-- V190 initialized legacy counters to one. New conflicts may have several
-- kinds per receipt, so never infer the split for mixed or reviewed rows.
UPDATE billing_conflict_kind k
JOIN billing_receipt_conflict c ON c.charge_no=k.charge_no
LEFT JOIN billing_conflict_kind other_kind
  ON other_kind.charge_no=k.charge_no AND other_kind.kind<>'legacy'
SET k.occurrences=c.occurrences
WHERE k.kind='legacy' AND k.occurrences=1 AND k.reviewed_count=0
  AND c.occurrences>1 AND other_kind.charge_no IS NULL;

-- Preserve real batch provenance. Physical verification is required before repacking.
INSERT INTO data_quality_issue(source_table,source_key,issue_type,original_data,resolution_status,resolution_note)
SELECT 'quota_package_label',CAST(q.label_id AS CHAR),'mixed_production_lots',
       JSON_OBJECT('status',q.status,'quantity',q.package_quantity,'sources',
         JSON_ARRAYAGG(JSON_OBJECT('batchId',s.batch_id,'quantity',s.source_qty,'lot',b.production_batch_no))),
       'review_required','同一包码关联多个生产批号。请核对实物及原始来源，未核实前请勿打印或发放。'
FROM quota_package_label q
JOIN quota_package_label_source s ON s.label_id=q.label_id
JOIN inventory_batch b ON b.batch_id=s.batch_id
GROUP BY q.label_id,q.status,q.package_quantity
HAVING COUNT(DISTINCT NULLIF(TRIM(b.production_batch_no),''))>1
ON DUPLICATE KEY UPDATE issue_id=data_quality_issue.issue_id;

-- Match EmergencyGrantService. Existing assignments remain under hospital control.
INSERT INTO data_quality_issue(source_table,source_key,issue_type,original_data,resolution_status,resolution_note)
SELECT 'sys_user_role',CAST(u.user_id AS CHAR),'conflicting_duties',
       JSON_OBJECT('assignments',JSON_ARRAYAGG(JSON_OBJECT('roleId',d.role_id,'duty',d.duty))),
       'review_required','存量账号存在互斥岗位，请医院核对并整改。原角色授权保留。'
FROM sys_user u JOIN sys_user_role ur ON ur.user_id=u.user_id
JOIN sys_role_duty d ON d.role_id=ur.role_id
WHERE u.deleted=0
GROUP BY u.user_id HAVING COUNT(DISTINCT d.duty)>1
ON DUPLICATE KEY UPDATE issue_id=data_quality_issue.issue_id;
