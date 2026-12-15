-- 退回、召回仅保留历史，唯一约束只覆盖仍有效的绑定。
ALTER TABLE spd_delivery_package_binding
  DROP INDEX uk_delivery_label,
  ADD COLUMN active_label_id BIGINT UNSIGNED GENERATED ALWAYS AS
    (CASE WHEN returned=0 AND recalled=0 THEN label_id ELSE NULL END) STORED COMMENT '当前有效配送标签',
  ADD UNIQUE KEY uk_delivery_active_label (active_label_id),
  ADD KEY idx_delivery_label_history (label_id, returned, recalled);

ALTER TABLE quota_package_event
  ADD COLUMN operator_id BIGINT UNSIGNED NULL COMMENT '操作用户ID，历史未知为空',
  ADD COLUMN operator_name VARCHAR(128) NULL COMMENT '操作账号快照';
