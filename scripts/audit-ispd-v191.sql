-- ISPD V191 只读核查。前 20 项为需复核的记录数，最后两项为迁移登记的待复核数。
-- 零异常不代表存在业务样本。登记只保留历史线索，不冻结库存或撤销角色。
SELECT 'stock_invalid' AS check_name,COUNT(*) AS record_count
  FROM inventory_balance b
  LEFT JOIN inventory_batch t USING(batch_id)
  LEFT JOIN warehouse_location l ON l.location_id=b.location_id
 WHERE t.product_id<>b.product_id OR t.batch_id IS NULL OR LEAST(b.available_qty,b.locked_qty,b.in_transit_qty,b.isolated_qty)<0 OR (b.location_id IS NOT NULL AND NOT(l.warehouse_id<=>b.warehouse_id))
UNION ALL
SELECT 'receipt_link',COUNT(*)
  FROM inventory_batch b
  LEFT JOIN receiving_order_item i ON i.item_id=b.receiving_item_id
 WHERE b.receiving_item_id IS NOT NULL AND (i.item_id IS NULL OR b.product_id<>i.product_id OR b.receiving_order_id<>i.receiving_order_id)
UNION ALL
SELECT 'high_trace_missing',COUNT(*)
  FROM high_value_charge h
 WHERE h.trace_code_id IS NULL
UNION ALL
SELECT 'high_trace_mismatch',COUNT(*)
  FROM high_value_charge h
  LEFT JOIN udi_trace_code t USING(trace_code_id)
 WHERE h.trace_code_id IS NOT NULL AND (t.trace_code_id IS NULL OR h.product_code<>t.product_code OR h.unique_code<>t.unique_code)
UNION ALL
SELECT 'pack_trace',COUNT(*)
  FROM quota_package_label q
  LEFT JOIN udi_trace_code t USING(trace_code_id)
 WHERE t.trace_code_id IS NULL OR q.label_no<>t.package_label_no
UNION ALL
SELECT 'pack_sources',COUNT(*)
  FROM (SELECT q.label_id
  FROM quota_package_label q
  LEFT JOIN quota_package_label_source s USING(label_id)
  LEFT JOIN inventory_batch b USING(batch_id) GROUP BY q.label_id
HAVING COUNT(DISTINCT NULLIF(TRIM(b.production_batch_no),''))<>1 OR COUNT(b.batch_id)<>COUNT(s.source_id) OR COUNT(NULLIF(TRIM(b.production_batch_no),''))<>COUNT(s.source_id) OR SUM(s.source_qty)<>MAX(q.package_quantity) OR MAX(q.product_id<>b.product_id)>0) x
UNION ALL
SELECT 'pack_plan',COUNT(*)
  FROM quota_packing_task
 WHERE package_count*package_quantity<>planned_loose_qty OR reserved_loose_qty<0 OR reserved_loose_qty>planned_loose_qty
UNION ALL
SELECT 'consumption_batch',COUNT(*)
  FROM department_consumption_item i
  LEFT JOIN inventory_batch b USING(batch_id)
 WHERE i.batch_id IS NOT NULL AND NOT(i.product_id<=>b.product_id)
UNION ALL
SELECT 'refund_event',COUNT(*)
  FROM his_refund r
  LEFT JOIN inventory_event e ON e.event_id=r.restored_event_id
 WHERE e.event_id IS NULL OR e.qty_change<=0
UNION ALL
SELECT 'low_refund',COUNT(*)
  FROM low_value_refund_line r
  LEFT JOIN inventory_event e ON e.event_id=r.restored_event_id
  LEFT JOIN department_consumption_item i ON i.item_id=r.consumption_item_id
 WHERE i.item_id IS NULL OR e.event_id IS NULL OR e.batch_id<>i.batch_id OR r.quantity<>e.qty_change
UNION ALL
SELECT 'low_overrefund',COUNT(*)
  FROM (SELECT r.consumption_item_id
  FROM low_value_refund_line r JOIN department_consumption_item i ON i.item_id=r.consumption_item_id GROUP BY r.consumption_item_id
HAVING SUM(r.quantity)>MAX(i.quantity)) x
UNION ALL
SELECT 'settlement_total',COUNT(*)
  FROM (SELECT b.settlement_id
  FROM settlement_bill b
  LEFT JOIN settlement_bill_item i USING(settlement_id) GROUP BY b.settlement_id
HAVING MAX(b.total_amount)<>COALESCE(SUM(i.amount),0)) x
UNION ALL
SELECT 'settlement_trace',COUNT(*)
  FROM settlement_bill_item i
  LEFT JOIN udi_trace_code t USING(trace_code_id)
 WHERE i.trace_code_id IS NOT NULL AND t.trace_code_id IS NULL
UNION ALL
SELECT 'role_conflicts',COUNT(*)
  FROM (SELECT user_id
  FROM sys_user_role JOIN sys_role_duty USING(role_id) JOIN sys_user USING(user_id)
 WHERE sys_user.deleted=0 GROUP BY user_id
HAVING COUNT(DISTINCT duty)>1) x
UNION ALL
SELECT 'product_unit',COUNT(*)
  FROM product
 WHERE deleted=0 AND (purchase_price<0 OR conversion_rate<=0 OR unit IS NULL OR TRIM(unit)='')
UNION ALL
SELECT 'safety',COUNT(*)
  FROM quota_finished_safety s
  LEFT JOIN warehouse w USING(warehouse_id)
  LEFT JOIN quota_package_template t USING(template_id)
 WHERE w.warehouse_id IS NULL OR t.template_id IS NULL OR s.target_packages<s.minimum_packages
UNION ALL
SELECT 'refusal',COUNT(*)
  FROM receipt_refusal f
  LEFT JOIN receiving_order_item i USING(item_id)
 WHERE i.item_id IS NULL OR f.quantity>i.unqualified_quantity
UNION ALL
SELECT 'putaway',COUNT(*)
  FROM putaway_allocation a
  LEFT JOIN warehouse_putaway p USING(batch_id)
  LEFT JOIN warehouse_location l ON l.location_id=a.location_id
 WHERE p.batch_id IS NULL OR NOT(p.warehouse_id<=>l.warehouse_id)
UNION ALL
SELECT 'billing_kind_counts',COUNT(*)
  FROM billing_conflict_kind k
  LEFT JOIN billing_receipt_conflict c USING(charge_no)
 WHERE c.charge_no IS NULL OR k.reviewed_count>k.occurrences OR k.occurrences=0
UNION ALL
SELECT 'allocation_excess',COUNT(*)
  FROM (SELECT a.batch_id
  FROM putaway_allocation a JOIN warehouse_putaway p USING(batch_id) GROUP BY a.batch_id
HAVING SUM(a.quantity)>MAX(p.quantity)) x
UNION ALL
SELECT 'review_mixed_lots',COUNT(*)
  FROM data_quality_issue
 WHERE issue_type='mixed_production_lots' AND resolution_status='review_required'
UNION ALL
SELECT 'review_role_conflicts',COUNT(*)
  FROM data_quality_issue
 WHERE issue_type='conflicting_duties' AND resolution_status='review_required';
