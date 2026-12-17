ALTER TABLE inventory_stocktaking
    ADD COLUMN review_round INT NOT NULL DEFAULT 1,
    ADD COLUMN rejection_reason VARCHAR(500) NULL;

-- 旧版多人复核在末级通过前一直保留草稿状态。
UPDATE inventory_stocktaking st
JOIN business_approval_run r
  ON BINARY r.document_key = CONCAT('stocktaking-management:stocktaking-approval:', st.stocktaking_no)
SET st.status = 'pending'
WHERE st.status = 'draft' AND r.status = 'pending';
