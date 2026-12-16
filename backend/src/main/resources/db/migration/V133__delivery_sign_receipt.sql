-- 历史签收未保存请求，不推断其明细摘要。每张配送单只允许一次签收。
ALTER TABLE spd_delivery_order
    ADD COLUMN sign_operation_id VARCHAR(96) NULL COMMENT '配送单内签收操作键',
    ADD COLUMN sign_payload_hash CHAR(64) CHARACTER SET ascii NULL COMMENT '规范化签收明细 SHA-256';
