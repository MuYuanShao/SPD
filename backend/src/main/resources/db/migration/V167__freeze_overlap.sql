-- 同一笔实物隔离仅记一次库存流水，多个冻结单可共同约束其解冻。
CREATE TABLE freeze_event_hold (
  recall_id BIGINT UNSIGNED NOT NULL,
  event_id BIGINT UNSIGNED NOT NULL,
  PRIMARY KEY (recall_id,event_id),
  KEY ix_freeze_event (event_id,recall_id),
  FOREIGN KEY (event_id) REFERENCES inventory_event(event_id)
) ENGINE=InnoDB;

INSERT INTO freeze_event_hold(recall_id,event_id)
SELECT r.recall_id,e.event_id FROM recall_event r JOIN inventory_event e
 ON e.source_biz_type='recall_event' AND e.source_biz_id=r.recall_id AND e.event_type='recall_isolate'
WHERE r.business_type='isolate' AND r.status='isolated';
