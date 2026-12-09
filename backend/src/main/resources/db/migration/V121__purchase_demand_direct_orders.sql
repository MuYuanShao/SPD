ALTER TABLE purchase_order
    ADD COLUMN source_demand_no VARCHAR(40) NULL COMMENT '来源采购需求编号',
    ADD KEY idx_purchase_order_source_demand (source_demand_no);

-- Preserve legacy plans and order links. Return only unfulfilled planned demands to the approval queue's historical conversion entry.
UPDATE purchase_demand pd
SET pd.demand_status = 'approved'
WHERE pd.demand_status = 'planned'
  AND EXISTS (
      SELECT 1 FROM purchase_plan_demand link
      JOIN purchase_plan pp ON pp.plan_id = link.plan_id
      WHERE link.demand_id = pd.demand_id AND pp.plan_status IN ('draft', 'approved', 'rejected')
  )
  AND NOT EXISTS (
      SELECT 1 FROM purchase_plan_demand link
      JOIN purchase_plan pp ON pp.plan_id = link.plan_id
      LEFT JOIN purchase_order po ON po.source_plan_id = pp.plan_id
      WHERE link.demand_id = pd.demand_id
        AND (pp.plan_status = 'executed' OR NULLIF(pp.converted_order_no, '') IS NOT NULL OR po.purchase_order_id IS NOT NULL)
  );

UPDATE approval_flow
SET status = 0
WHERE feature_code = 'purchase-management' AND node_code = 'plan-approval';
