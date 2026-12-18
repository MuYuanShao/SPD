-- Feed one uninterrupted mysql --batch --skip-column-names --raw session to
-- v126_provenance.py. No data changes. Never print the row stream to a console.
SET TRANSACTION ISOLATION LEVEL REPEATABLE READ;
START TRANSACTION WITH CONSISTENT SNAPSHOT, READ ONLY;

SELECT JSON_ARRAY('v126-snapshot/1', UUID(), UTC_TIMESTAMP(6),
                  SHA2(CONCAT_WS('|', @@server_uuid, DATABASE()), 256),
                  (SELECT MAX(CAST(version AS UNSIGNED)) FROM flyway_schema_history
                    WHERE success = 1 AND version REGEXP '^[0-9]+$'),
                  (SELECT COUNT(*) FROM flyway_schema_history WHERE success = 0),
                  (SELECT IF(COUNT(*) = 3, COUNT(DISTINCT version), 0) FROM flyway_schema_history
                    WHERE version IN ('123', '124', '125') AND success = 1),
                  (SELECT CAST(checksum AS CHAR) FROM flyway_schema_history
                    WHERE version = '126' AND success = 1),
                  (SELECT COUNT(*) FROM product),
                  (SELECT COUNT(*) FROM pending_product_application));

SELECT JSON_ARRAY('product', CAST(product_id AS CHAR),
                  SHA2(JSON_ARRAY(product_code, create_time), 256),
                  CAST(update_time AS CHAR), IF(deleted = 0, 'catalog', 'deleted'),
                  CAST(min_purchase_qty AS CHAR), CAST(conversion_rate AS CHAR),
                  CAST(purchase_package_qty AS CHAR))
  FROM product ORDER BY product_id;

SELECT JSON_ARRAY('pending_product_application', CAST(application_id AS CHAR),
                  SHA2(JSON_ARRAY(application_no, create_time), 256),
                  CAST(update_time AS CHAR),
                  CASE WHEN approval_status = 'approved' THEN 'approved'
                       WHEN approval_status = 'rejected' THEN 'rejected'
                       WHEN approval_status LIKE 'pending%' THEN 'pending'
                       ELSE 'other' END,
                  CAST(min_purchase_qty AS CHAR), CAST(conversion_rate AS CHAR),
                  CAST(purchase_package_qty AS CHAR))
  FROM pending_product_application ORDER BY application_id;

SELECT JSON_ARRAY('end-v126-snapshot/1', UTC_TIMESTAMP(6));
COMMIT;
