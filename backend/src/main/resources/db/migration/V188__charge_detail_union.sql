CREATE VIEW spd_charge_detail_all AS
SELECT charge_id,charge_no,external_charge_no,source_system,operation_no,dept_name,patient_dept,ordering_dept,
       executing_dept,actual_dept,cost_dept,deduction_warehouse_id,patient_no,product_code,udi_code,unique_code,
       quantity,amount,status,charge_time,create_time,trace_code_id,NULL AS patient_name_masked,'high' AS charge_kind
FROM high_value_charge
UNION ALL
SELECT h.charge_detail_id,CONCAT('LV-',h.charge_detail_id),h.external_charge_no,h.source_system,NULL,h.dept_name,
       NULL,NULL,NULL,NULL,NULL,c.warehouse_id,h.patient_no,h.product_code,NULL,NULL,h.quantity,h.amount,
       CASE WHEN h.status='charged' AND EXISTS(SELECT 1 FROM low_value_refund f WHERE f.charge_detail_id=h.charge_detail_id)
            THEN 'partial_refund' ELSE h.status END,
       h.charge_time,h.create_time,NULL,h.patient_name_masked,'low'
  FROM his_charge_detail h JOIN product p ON p.product_code=h.product_code AND p.is_high_value=0
  LEFT JOIN low_value_his_binding r ON r.charge_detail_id=h.charge_detail_id
  LEFT JOIN department_consumption_item i ON i.item_id=r.consumption_item_id
  LEFT JOIN department_consumption c ON c.consumption_id=i.consumption_id
 WHERE NOT EXISTS (SELECT 1 FROM high_value_charge v WHERE v.external_charge_no=h.external_charge_no);
