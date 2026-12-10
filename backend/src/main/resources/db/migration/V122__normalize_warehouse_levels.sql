UPDATE warehouse
SET warehouse_type = CASE
    WHEN warehouse_type LIKE '%三级%' THEN '三级库'
    WHEN warehouse_type LIKE '%二级%' OR TRIM(warehouse_type) = '科室库' THEN '二级库'
    ELSE '一级库'
END
WHERE TRIM(warehouse_type) NOT IN ('一级库', '二级库', '三级库')
  AND (warehouse_type LIKE '%三级%' OR warehouse_type LIKE '%二级%'
       OR warehouse_type LIKE '%一级%' OR warehouse_type LIKE '%中心%'
       OR TRIM(warehouse_type) IN ('冷库', '冷链库', '科室库', '虚拟库'));
