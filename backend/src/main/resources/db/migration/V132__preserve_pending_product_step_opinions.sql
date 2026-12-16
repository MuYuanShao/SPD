-- 保留旧版目录申请的逐步审批意见。已有可空 JSON 列时不改动任何数据。
-- 若同名列类型或可空性不兼容，ADD COLUMN 将因重名失败，禁止隐式转换。
SET @spd_v132_sql = IF(
    EXISTS (
        SELECT 1 FROM information_schema.columns
        WHERE table_schema = DATABASE()
          AND table_name = 'pending_product_application'
          AND column_name = 'step_opinions'
          AND data_type = 'json'
          AND is_nullable = 'YES'
          AND generation_expression = ''
    ),
    'SELECT 1',
    'ALTER TABLE pending_product_application ADD COLUMN step_opinions JSON NULL COMMENT ''历史逐步审批意见'''
);
PREPARE spd_v132_stmt FROM @spd_v132_sql;
EXECUTE spd_v132_stmt;
DEALLOCATE PREPARE spd_v132_stmt;
SET @spd_v132_sql = NULL;
