-- Capture the original instance status for cancellation before physical handoff.
ALTER TABLE stock_return_item ADD COLUMN reserved_from_status VARCHAR(32) NULL;

-- Two rounded cumulative amounts may differ from the exact line by up to one cent.
-- Historical four-decimal credits remain valid.
ALTER TABLE settlement_bill_item
  DROP CHECK ck_settlement_item_values_v152,
  ADD CONSTRAINT ck_settlement_item_values_v175 CHECK (
    unit_price >= 0 AND (
      (source_biz_type NOT IN ('supplier_return_credit','department_return_credit','his_refund') AND quantity > 0 AND amount >= 0)
      OR (source_biz_type IN ('supplier_return_credit','department_return_credit','his_refund')
          AND quantity < 0 AND amount <= 0 AND ABS(amount - quantity * unit_price) <= 0.01)
    )
  );
