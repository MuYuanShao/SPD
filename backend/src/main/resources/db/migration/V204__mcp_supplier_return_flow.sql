CREATE TABLE mcp_supplier_return_flow (
  return_id BIGINT PRIMARY KEY,
  stage VARCHAR(32) NOT NULL,
  approved_by BIGINT NOT NULL,
  approved_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  rejection_reason VARCHAR(500),
  carrier VARCHAR(100),
  tracking_no VARCHAR(100),
  handoff_proof VARCHAR(500),
  shipped_by BIGINT,
  shipped_at DATETIME(6)
) ENGINE=InnoDB;

CREATE TABLE mcp_supplier_return_action (
  message_id CHAR(36) PRIMARY KEY,
  payload_hash CHAR(64) NOT NULL,
  return_id BIGINT NOT NULL,
  payload JSON NOT NULL,
  received_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  KEY idx_mcp_return_actions(return_id)
) ENGINE=InnoDB;

CREATE TABLE mcp_supplier_return_signed (
  return_id BIGINT NOT NULL,
  item_id BIGINT NOT NULL,
  signed_qty DECIMAL(18,0) NOT NULL,
  PRIMARY KEY(return_id,item_id)
) ENGINE=InnoDB;
