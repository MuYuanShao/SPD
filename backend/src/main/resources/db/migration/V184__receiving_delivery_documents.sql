ALTER TABLE receiving_order
    ADD COLUMN delivery_note_no VARCHAR(80) NULL,
    ADD COLUMN original_note_no VARCHAR(80) NULL,
    ADD COLUMN original_note_amount DECIMAL(18,2) NULL,
    ADD COLUMN shipment_amount DECIMAL(18,2) NULL,
    ADD CONSTRAINT chk_receiving_documents CHECK (
        (delivery_note_no IS NULL AND original_note_no IS NULL AND original_note_amount IS NULL AND shipment_amount IS NULL)
        OR (delivery_note_no IS NOT NULL AND original_note_no IS NOT NULL
            AND original_note_amount IS NOT NULL AND original_note_amount >= 0
            AND shipment_amount IS NOT NULL AND shipment_amount >= 0)
    );
