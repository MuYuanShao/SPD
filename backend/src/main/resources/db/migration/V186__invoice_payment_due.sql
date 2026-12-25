ALTER TABLE supplier_invoice ADD COLUMN payment_due_date DATE NULL, ADD INDEX idx_payment_due (status,payment_due_date);
