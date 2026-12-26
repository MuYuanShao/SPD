package com.hospital.spd.supplychain.service;

import com.hospital.spd.common.service.DocumentKind;
import com.hospital.spd.common.service.InventoryEventCommand;
import com.hospital.spd.specialty.service.HighValueTraceFlowService;
import com.hospital.spd.supplychain.SupplyChainSupport;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.*;

@Service
public class SurgeryService {
    private final JdbcTemplate db;
    private final SupplyChainSupport stock;
    private final InventoryMovementService movement;
    private final DepartmentRequisitionAccessService access;
    private final HighValueTraceFlowService traces;
    private final SettlementPointService settlements;

    public SurgeryService(JdbcTemplate db, SupplyChainSupport stock, InventoryMovementService movement,
                          DepartmentRequisitionAccessService access, HighValueTraceFlowService traces,
                          SettlementPointService settlements) {
        this.db=db;
        this.stock=stock;
        this.movement=movement;
        this.access=access;
        this.traces=traces;
        this.settlements=settlements;
    }

    public record Request(Long admissionId,String patientNo,String surgeryNo,Long warehouseId,LocalDate validUntil,
                          boolean temporaryEntry,String productCode,String productName,String specModel,Long categoryId,
                          Long supplierId,String unit,BigDecimal price,String scanCode,String productionLot,LocalDate expireDate,
                          Boolean chargeable) {}

    public Map<String,Object> list(Long admissionId,String surgeryNo) {
        var scope=new StringBuilder();
        List<Object> args=new ArrayList<>();
        access.appendDepartmentOptionsScope(scope,args,"w.dept_id");
        var warehouses=db.queryForList("""
                SELECT w.warehouse_id id,CONCAT(w.campus_name,' / ',w.warehouse_name) name FROM warehouse w
                JOIN sys_dept d ON d.dept_id=w.dept_id AND d.status=1 AND d.deleted=0
                WHERE w.status=1 AND w.deleted=0
                """+scope,args.toArray());
        if (surgeryNo!=null && !surgeryNo.isBlank()) {
            scope.append(" AND a.surgery_no=?");
            args.add(surgeryNo.trim());
        }
        var rows=db.queryForList("""
                SELECT a.admission_id id,a.patient_no patientNo,a.surgery_no surgeryNo,w.warehouse_name warehouseName,
                       a.product_name productName,a.spec_model specModel,a.temporary_entry temporaryEntry,
                       DATE_FORMAT(a.valid_until,'%Y-%m-%d') validUntil,a.closed_at closedAt,
                       a.chargeable,(SELECT COUNT(*) FROM surgery_unit u WHERE u.admission_id=a.admission_id AND u.active_code IS NOT NULL) held
                  FROM surgery_admission a JOIN warehouse w ON w.warehouse_id=a.warehouse_id AND w.dept_id=a.dept_id
                 WHERE 1=1
                """+scope+" ORDER BY a.admission_id DESC LIMIT 200",args.toArray());
        List<Map<String,Object>> units=List.of();
        if (admissionId!=null) {
            access.requireDepartment(id("SELECT dept_id FROM surgery_admission WHERE admission_id=?",admissionId));
            units=db.queryForList("""
                    SELECT scan_code scanCode,stage,state,production_lot productionLot,expire_date expireDate,
                           trace_code_id traceCodeId,balance_id balanceId,consumption_id consumptionId,charge_id chargeId,prepared_at preparedAt
                      FROM surgery_unit WHERE admission_id=? ORDER BY unit_id DESC
                    """,admissionId);
        }
        return Map.of("rows",rows,"units",units,"warehouses",warehouses,
                "suppliers",db.queryForList("SELECT supplier_id id,supplier_name name FROM supplier WHERE status=1 AND deleted=0"),
                "categories",db.queryForList("SELECT category_id id,category_name name FROM product_category WHERE status=1 AND deleted=0"));
    }

    @Transactional
    public long act(String action,Request r) {
        String patient=text(r.patientNo(),64), surgery=text(r.surgeryNo(),64);
        if ("admit".equals(action)) {
            long key=admit(r,patient,surgery);
            stock.writeAudit("surgery","admit",key,"GT-"+key,"跟台准入");
            return key;
        }
        var a=row("""
                SELECT a.*,d.dept_name FROM surgery_admission a JOIN sys_dept d ON d.dept_id=a.dept_id
                WHERE admission_id=? AND closed_at IS NULL FOR UPDATE
                """,r.admissionId());
        long key=num(a,"admission_id"), dept=num(a,"dept_id"), warehouse=num(a,"warehouse_id");
        access.requireDepartment(dept);
        if (!patient.equals(a.get("patient_no")) || !surgery.equals(a.get("surgery_no")))
            throw new IllegalArgumentException("患者或手术与准入单不一致");
        if (!Set.of("return","close").contains(action)) {
            access.requireDestinationWarehouse(dept,warehouse);
            if (id("SELECT COUNT(*) FROM surgery_admission WHERE admission_id=? AND valid_until>=CURRENT_DATE",key)==0)
                throw new IllegalArgumentException("跟台准入已过期，仅可交还与核对");
        }
        String code="close".equals(action) ? "" : text(r.scanCode(),120);
        switch (action) {
            case "prepare","add" -> hold(a,r,action,code);
            case "return","use" -> resolve(a,code,action.equals("use"));
            case "close" -> {
                if (id("SELECT COUNT(*) FROM surgery_unit WHERE admission_id=? AND active_code IS NOT NULL",key)>0)
                    throw new IllegalArgumentException("尚有未核对唯一码，请逐码使用或交还");
                db.update("UPDATE surgery_admission SET closed_by=?,closed_at=NOW() WHERE admission_id=?",stock.operatorId(),key);
            }
            default -> throw new IllegalArgumentException("未知跟台操作");
        }
        stock.writeAudit("surgery",action,key,"GT-"+key,"跟台核对 "+code);
        return key;
    }

    private long admit(Request r,String patient,String surgery) {
        long dept=id("SELECT dept_id FROM warehouse WHERE warehouse_id=? AND dept_id IS NOT NULL",r.warehouseId());
        access.requireDepartment(dept);
        access.requireDestinationWarehouse(dept,r.warehouseId());
        valid(r.validUntil());
        String insert="""
                INSERT INTO surgery_admission(patient_no,surgery_no,warehouse_id,dept_id,valid_until,created_by,
                  temporary_entry,product_id,product_name,spec_model,category_id,supplier_id,unit,price,chargeable)
                """;
        if (r.temporaryEntry()) {
            if (r.price()==null || r.price().signum()<=0 || r.price().stripTrailingZeros().scale()>6 || r.price().compareTo(BigDecimal.TEN.pow(14))>=0)
                throw new IllegalArgumentException("临时准入单价须为正数，最多四位小数");
            row("SELECT category_id FROM product_category WHERE category_id=? AND deleted=0 AND status=1",r.categoryId());
            row("SELECT supplier_id FROM supplier WHERE supplier_id=? AND deleted=0 AND status=1",r.supplierId());
            db.update(insert+" VALUES(?,?,?,?,?,?,1,NULL,?,?,?,?,?,?,?)",patient,surgery,r.warehouseId(),dept,r.validUntil(),
                    stock.operatorId(),text(r.productName(),100),text(r.specModel(),100),r.categoryId(),r.supplierId(),text(r.unit(),20),r.price(),!Boolean.FALSE.equals(r.chargeable()));
        } else {
            if (db.update(insert+"""
                    SELECT ?,?,?,?,?,?,0,p.product_id,p.product_name,p.spec_model,p.category_id,p.supplier_id,p.unit,p.purchase_price,p.is_chargeable
                      FROM product p JOIN supplier s ON s.supplier_id=p.supplier_id AND s.status=1 AND s.deleted=0
                     WHERE p.product_code=? AND p.status=1 AND p.deleted=0 AND p.is_high_value=1 AND p.purchase_price>0
                    """,patient,surgery,r.warehouseId(),dept,r.validUntil(),stock.operatorId(),text(r.productCode(),50))!=1)
                throw new IllegalArgumentException("请核对在用高值目录编码、供应商及采购单价");
        }
        return id("SELECT LAST_INSERT_ID()");
    }

    private void hold(Map<String,Object> a,Request r,String stage,String code) {
        long key=num(a,"admission_id"), wh=num(a,"warehouse_id");
        rejectExchanged(code);
        if (id("SELECT COUNT(*) FROM surgery_unit WHERE active_code=?",code)>0)
            throw new IllegalArgumentException("该唯一码已备台");
        var existing=db.queryForList("SELECT trace_code_id FROM udi_trace_code WHERE unique_code=? OR udi_code=? FOR UPDATE",code,code);
        Long trace=null,balance=null;
        String lot=null;
        LocalDate expiry=null;
        if (!existing.isEmpty()) {
            if (existing.size()!=1 || temporary(a)) throw new IllegalArgumentException("唯一码已登记，不能作临时跟台物资");
            trace=num(existing.get(0),"trace_code_id");
            long product=num(a,"product_id");
            var unit=traces.requireUnitsByIds(List.of(trace),product,wh,List.of("signed")).get(0);
            var batch=safeStock(a,trace,"signed");
            lot=(String)batch.get("production_batch_no");
            expiry=db.queryForObject("SELECT expire_date FROM inventory_batch WHERE batch_id=?",LocalDate.class,unit.batchId());
            balance=stock.reserveSpecificBatch(wh,product,unit.batchId(),BigDecimal.ONE).balanceId();
            lifecycle(trace,"signed","surgery_held");
        } else {
            if (id("SELECT COUNT(*) FROM surgery_unit WHERE scan_code=? AND balance_id IS NULL",code)>0)
                throw new IllegalArgumentException("跟台暂存码已登记过，不可复用");
            lot=text(r.productionLot(),50);
            expiry=r.expireDate();
            valid(expiry);
        }
        db.update("""
                INSERT INTO surgery_unit(admission_id,scan_code,stage,production_lot,expire_date,trace_code_id,balance_id,prepared_by)
                VALUES(?,?,?,?,?,?,?,?)
                """,key,code,stage,lot,expiry,trace,balance,stock.operatorId());
    }

    private void resolve(Map<String,Object> a,String code,boolean use) {
        long key=num(a,"admission_id"), wh=num(a,"warehouse_id");
        var u=row("SELECT * FROM surgery_unit WHERE admission_id=? AND active_code=? FOR UPDATE",key,code);
        long unit=num(u,"unit_id");
        if (use) {
            if (!"held".equals(u.get("state"))) throw new IllegalArgumentException("该码已登记，等待计费回传");
            checkUse(a,u);
            if (flag(a,"chargeable")) {
                db.update("UPDATE surgery_unit SET state='pending' WHERE unit_id=?",unit);
                return;
            }
        }
        Long trace=null,consumption=null;
        if (u.get("balance_id")!=null) {
            trace=num(u,"trace_code_id");
            movement.releaseLockedToAvailable(num(u,"balance_id"),BigDecimal.ONE);
            lifecycle(trace,"surgery_held","signed");
        }
        if (use) {
            long product=productForUse(a);
            if (trace==null) trace=receive(wh,product,u);
            String no=stock.nextNo(DocumentKind.DEPARTMENT_CONSUMPTION);
            db.update("""
                    INSERT INTO department_consumption(consumption_no,dept_id,warehouse_id,consumption_type,
                      related_biz_type,operation_id,status,consume_by)
                    VALUES (?,?,?,'department_consumption','manual_high_value',?,'confirmed',?)
                    """,no,a.get("dept_id"),wh,"surgery:"+unit,stock.operatorId());
            consumption=id("SELECT LAST_INSERT_ID()");
            traces.consumeUnits(traces.requireUnitsByIds(List.of(trace),product,wh,List.of("signed")),consumption,no,
                    product,wh,(String)a.get("dept_name"),(String)a.get("patient_no"),"***");
            settlements.generateForConsumption(consumption);
        }
        db.update("""
                UPDATE surgery_unit SET state=?,trace_code_id=?,consumption_id=?,resolved_at=NOW(),resolved_by=?
                WHERE unit_id=?
                """,use?"used":"returned",trace,consumption,stock.operatorId(),unit);
    }

    private Map<String,Object> safeStock(Map<String,Object> a,long trace,String state) {
        return row("""
                SELECT b.production_batch_no,b.expire_date FROM inventory_batch_trace_code t
                  JOIN udi_trace_code c ON c.trace_code_id=t.trace_code_id
                  JOIN inventory_batch b ON b.batch_id=t.batch_id
                 WHERE t.trace_code_id=? AND t.current_warehouse_id=? AND t.lifecycle_status=? AND c.current_status=?
                   AND c.trace_scope='high_value' AND c.risk_level='normal' AND NULLIF(TRIM(c.patient_no),'') IS NULL
                   AND b.status=1 AND b.supplier_id=? AND b.product_id=?
                   AND (b.expire_date IS NULL OR b.expire_date>=CURRENT_DATE)
                   AND (c.expire_date IS NULL OR c.expire_date>=CURRENT_DATE)
                   AND NOT EXISTS(SELECT 1 FROM udi_trace_patient_binding x WHERE x.trace_code_id=t.trace_code_id AND x.binding_status='bound')
                 FOR UPDATE
                """,trace,a.get("warehouse_id"),state,state,a.get("supplier_id"),a.get("product_id"));
    }

    private void checkUse(Map<String,Object> a,Map<String,Object> u) {
        rejectExchanged((String)u.get("scan_code"));
        if (id("SELECT COUNT(*) FROM surgery_unit WHERE unit_id=? AND expire_date<CURRENT_DATE",u.get("unit_id"))>0)
            throw new IllegalArgumentException("跟台耗材已过期");
        if (!temporary(a)) {
            long product=productForUse(a);
            id("SELECT product_id FROM product WHERE product_id=? AND is_chargeable=?",product,a.get("chargeable"));
        }
        if (u.get("balance_id")!=null) safeStock(a,num(u,"trace_code_id"),"surgery_held");
    }

    record BillingUnit(long unit,long trace,Map<String,Object> product) {}

    /** Called only inside the existing billing transaction. A failed charge restores the reservation. */
    @Transactional(propagation=org.springframework.transaction.annotation.Propagation.MANDATORY)
    public BillingUnit prepareBilling(Map<String,Object> body) {
        String code=Objects.toString(body.get("uniqueCode"),"").trim();
        if (code.isBlank()) code=Objects.toString(body.get("udiCode"),"").trim();
        if (code.isBlank()) return null;
        var keys=db.queryForList("SELECT admission_id FROM surgery_unit WHERE active_code=?",Long.class,code);
        if (keys.isEmpty()) {
            var matches=db.queryForList("""
                    SELECT u.active_code FROM surgery_unit u JOIN udi_trace_code c ON c.trace_code_id=u.trace_code_id
                    WHERE u.active_code IS NOT NULL AND (c.unique_code=? OR c.udi_code=?)
                    """,String.class,code,code);
            if (matches.size()>1) throw new IllegalArgumentException("跟台码不唯一，请核对唯一码");
            if (!matches.isEmpty()) {
                code=matches.get(0);
                keys=db.queryForList("SELECT admission_id FROM surgery_unit WHERE active_code=?",Long.class,code);
            }
        }
        if (keys.isEmpty()) return null;
        long key=keys.get(0);
        var a=row("""
                SELECT a.*,d.dept_name FROM surgery_admission a JOIN sys_dept d ON d.dept_id=a.dept_id
                WHERE admission_id=? AND valid_until>=CURRENT_DATE AND chargeable=1 AND closed_at IS NULL FOR UPDATE
                """,key);
        var units=db.queryForList("SELECT * FROM surgery_unit WHERE admission_id=? AND active_code=? FOR UPDATE",key,code);
        if (units.isEmpty()) return null;
        var u=units.get(0);
        if (!"pending".equals(u.get("state")) || !a.get("patient_no").equals(body.get("patientNo"))
                || !a.get("surgery_no").equals(body.get("operationNo")) || !a.get("dept_name").equals(body.get("deptName")))
            throw new IllegalArgumentException("跟台待计费记录、患者、手术或科室不一致");
        long wh=num(a,"warehouse_id");
        access.requireDestinationWarehouse(num(a,"dept_id"),wh);
        checkUse(a,u);
        long product=productForUse(a);
        long trace;
        if (u.get("balance_id")!=null) {
            trace=num(u,"trace_code_id");
            movement.releaseLockedToAvailable(num(u,"balance_id"),BigDecimal.ONE);
            lifecycle(trace,"surgery_held","signed");
        } else trace=receive(wh,product,u);
        return new BillingUnit(num(u,"unit_id"),trace,row("""
                SELECT product_id productId,product_code productCode,product_name productName,unit,purchase_price purchasePrice
                FROM product WHERE product_id=? FOR UPDATE
                """,product));
    }

    private long productForUse(Map<String,Object> a) {
        if (!temporary(a)) return id("""
                SELECT product_id FROM product WHERE product_id=? AND supplier_id=? AND status=1 AND deleted=0
                  AND is_high_value=1 AND purchase_price>0 FOR UPDATE
                """,a.get("product_id"),a.get("supplier_id"));
        if (a.get("product_id")!=null) return num(a,"product_id");
        // Historical reference only. Neither an active catalogue entry nor a purchasable product.
        db.update("""
                INSERT INTO product(product_code,product_name,spec_model,category_id,supplier_id,unit,purchase_price,
                                    status,deleted,is_high_value,is_chargeable)
                VALUES(?,?,?,?,?,?,?,0,1,1,?)
                ""","GT-"+UUID.randomUUID(),a.get("product_name"),a.get("spec_model"),a.get("category_id"),
                a.get("supplier_id"),a.get("unit"),a.get("price"),a.get("chargeable"));
        long ref=id("SELECT LAST_INSERT_ID()");
        db.update("UPDATE surgery_admission SET product_id=? WHERE admission_id=?",ref,a.get("admission_id"));
        return ref;
    }

    private long receive(long wh,long product,Map<String,Object> u) {
        String code=(String)u.get("scan_code"), batchNo=stock.nextNo(DocumentKind.INVENTORY_BATCH);
        if (id("SELECT COUNT(*) FROM udi_trace_code WHERE unique_code=? OR udi_code=?",code,code)>0)
            throw new IllegalArgumentException("唯一码已入库，请核实来源");
        if (db.update("""
                INSERT INTO inventory_batch(system_batch_no,product_id,supplier_id,production_batch_no,expire_date,
                      batch_unit_price,ownership_type,settlement_mode,status,initial_stock)
                SELECT ?,p.product_id,p.supplier_id,?,?,p.purchase_price,'consignment','actual_sale',1,0 FROM product p
                  JOIN supplier s ON s.supplier_id=p.supplier_id AND s.deleted=0 AND s.status=1 WHERE p.product_id=?
                """,batchNo,u.get("production_lot"),u.get("expire_date"),product)!=1)
            throw new IllegalArgumentException("跟台供应商不可用");
        long batch=id("SELECT LAST_INSERT_ID()");
        db.update("""
                INSERT INTO udi_trace_code(udi_code,unique_code,trace_scope,product_code,product_name,spec_model,
                     batch_no,expire_date,current_status,current_location,risk_level,last_event_time)
                SELECT ?,?,'high_value',p.product_code,p.product_name,p.spec_model,?,?,'signed',w.warehouse_name,'normal',NOW()
                  FROM product p JOIN warehouse w ON w.warehouse_id=? WHERE p.product_id=?
                """,code,code,batchNo,u.get("expire_date"),wh,product);
        long trace=id("SELECT LAST_INSERT_ID()");
        db.update("""
                INSERT INTO inventory_batch_trace_code(batch_id,trace_code_id,receiving_item_id,current_warehouse_id,lifecycle_status)
                VALUES(?,?,0,?,'signed')
                """,batch,trace,wh);
        Long event=stock.receiveAvailable(wh,product,batch,BigDecimal.ONE,"surgery_in","surgery_unit",num(u,"unit_id"),"跟台实际使用入库");
        stock.linkInventoryEventTraceCodes(event,List.of(new InventoryEventCommand.TraceLink(trace,"high_value_unit",BigDecimal.ONE)));
        db.update("""
                INSERT INTO udi_trace_event(trace_code_id,event_no,event_type,event_name,biz_no,operator_name,event_time,status,sort_order)
                VALUES(?,?,'surgery_in','跟台使用入库',?,?,NOW(),'done',60)
                """,trace,stock.nextNo(DocumentKind.UDI_TRACE_EVENT),batchNo,String.valueOf(stock.operatorId()));
        return trace;
    }

    private void lifecycle(long trace,String from,String to) {
        if (db.update("UPDATE inventory_batch_trace_code SET lifecycle_status=? WHERE trace_code_id=? AND lifecycle_status=?",to,trace,from)!=1)
            throw new IllegalArgumentException("唯一码状态已变化");
        if (db.update("UPDATE udi_trace_code SET current_status=? WHERE trace_code_id=? AND current_status=?",to,trace,from)!=1)
            throw new IllegalArgumentException("唯一码追溯状态已变化，请复核");
    }
    private void rejectExchanged(String code) {
        if (!db.queryForList("SELECT correction_id FROM low_unit_correction WHERE old_code=? AND state='approved' FOR SHARE",code).isEmpty())
            throw new IllegalArgumentException("该 UDI 已修正，不可用于跟台");
        if (!db.queryForList("SELECT exchange_id FROM free_exchange WHERE original_udi=? FOR SHARE",code).isEmpty())
            throw new IllegalArgumentException("该 UDI 已有换货历史，不可用于跟台");
    }
    private static boolean temporary(Map<String,Object> row) {
        return flag(row,"temporary_entry");
    }
    private static boolean flag(Map<String,Object> row,String name) {
        return Boolean.TRUE.equals(row.get(name)) || "1".equals(String.valueOf(row.get(name)));
    }
    private static long num(Map<String,Object> row,String key) { return ((Number)row.get(key)).longValue(); }
    private long id(String sql,Object... args) {
        var ids=db.queryForList(sql,Long.class,args);
        if (ids.size()!=1 || ids.get(0)==null) throw new IllegalArgumentException("请核对跟台单及耗材资料");
        return ids.get(0);
    }
    private Map<String,Object> row(String sql,Object... args) {
        var rows=db.queryForList(sql,args);
        if (rows.size()!=1) throw new IllegalArgumentException("请核对跟台单、唯一码及关联资料");
        return rows.get(0);
    }
    private static String text(String value,int size) {
        if (value==null || value.isBlank() || value.trim().length()>size) throw new IllegalArgumentException("请核对跟台必填资料及长度");
        return value.trim();
    }
    private void valid(LocalDate date) {
        if (date==null || date.isBefore(db.queryForObject("SELECT CURRENT_DATE",LocalDate.class)))
            throw new IllegalArgumentException("请填写未过期的有效期");
    }
}
