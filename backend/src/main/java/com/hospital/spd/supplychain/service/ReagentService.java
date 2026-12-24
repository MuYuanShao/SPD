package com.hospital.spd.supplychain.service;

import com.hospital.spd.common.OperatorContextProvider;
import com.hospital.spd.common.service.AuditLogService;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.math.BigDecimal;
import java.util.*;

@Service
@Transactional
public class ReagentService {
    public record Input(String code,String trigger,BigDecimal quantity,int openHours,int machineHours,
                        String instrument,String requestKey,boolean enabled) {}
    private final JdbcTemplate db;
    private final DepartmentRequisitionAccessService access;
    private final OperatorContextProvider actors;
    private final InventoryMovementService stock;
    private final SettlementPointService settlements;
    private final AuditLogService audit;
    public ReagentService(JdbcTemplate db,DepartmentRequisitionAccessService access,OperatorContextProvider actors,
                          InventoryMovementService stock,SettlementPointService settlements,AuditLogService audit) {
        this.db=db;this.access=access;this.actors=actors;this.stock=stock;this.settlements=settlements;this.audit=audit;
    }
    private static long id(Map<String,Object> row,String key){return ((Number)row.get(key)).longValue();}
    private static void require(boolean condition,String message){if(!condition)throw new IllegalArgumentException(message);}

    public void snapshot(long batch) {
        int rows=db.update("""
                INSERT INTO reagent_batch(batch_id,trigger_point,capacity,open_hours,machine_hours)
                SELECT b.batch_id,r.trigger_point,r.capacity,r.open_hours,r.machine_hours FROM inventory_batch b
                  JOIN reagent_rule r ON r.product_id=b.product_id AND r.enabled=1
                 WHERE b.batch_id=? AND b.ownership_type='consignment' AND b.settlement_mode='department_receipt'
                """,batch);
        if(rows==1)db.update("UPDATE inventory_batch SET settlement_mode='reagent' WHERE batch_id=?",batch);
    }

    public void sign(String source,long document) {
        var rows=db.queryForList("""
                SELECT e.event_id,e.batch_id,e.product_id,e.warehouse_id,e.qty_change,r.trigger_point,r.capacity
                  FROM inventory_event e JOIN reagent_batch r ON r.batch_id=e.batch_id
                  JOIN warehouse w ON w.warehouse_id=e.warehouse_id
                 WHERE e.source_biz_type=? AND e.source_biz_id=? AND e.qty_change>0
                   AND e.event_type IN ('delivery_sign_in','warehouse_transfer_in')
                   AND (w.warehouse_type LIKE '%二级%' OR w.warehouse_type LIKE '%科室库%' OR w.warehouse_type LIKE '%三级%'
                        OR w.warehouse_type IN ('secondary','tertiary')) ORDER BY e.event_id FOR UPDATE
                """,source,document);
        for(var row:rows) {
            long event=id(row,"event_id");
            if(!db.queryForList("SELECT bottle_id FROM reagent_bottle WHERE sign_event=? FOR UPDATE",event).isEmpty())continue;
            BigDecimal qty=(BigDecimal)row.get("qty_change");
            long warehouse=id(row,"warehouse_id"),batch=id(row,"batch_id");
            var reservation=stock.reserveSpecificBatch(warehouse,id(row,"product_id"),batch,qty);
            int count=qty.intValueExact();
            for(int i=1;i<=count;i++) {
                db.update("""
                        INSERT INTO reagent_bottle(code,sign_event,sequence_no,batch_id,warehouse_id,balance_id,remaining)
                        VALUES(?,?,?,?,?,?,?)
                        ""","RG-"+event+"-"+i,event,i,batch,warehouse,reservation.balanceId(),row.get("capacity"));
                if("sign".equals(row.get("trigger_point")))settlements.reagent(db.queryForObject("SELECT LAST_INSERT_ID()",Long.class));
            }
        }
    }

    private static final String EXPIRY="""
            LEAST(COALESCE(DATE_ADD(b.expire_date,INTERVAL 1 DAY),'9999-12-31 00:00:00'),
                  COALESCE(DATE_ADD(t.opened_at,INTERVAL r.open_hours HOUR),'9999-12-31 00:00:00'),
                  COALESCE(DATE_ADD(t.loaded_at,INTERVAL r.machine_hours HOUR),'9999-12-31 00:00:00'))
            """;
    public Map<String,Object> list(String keyword) {
        access.requirePermission("cold-chain-monitoring");
        var where=new StringBuilder(" WHERE (t.code LIKE ? OR p.product_code LIKE ? OR p.product_name LIKE ?)");
        List<Object> args=new ArrayList<>();
        for(int i=0;i<3;i++)args.add("%"+keyword.trim()+"%");
        access.appendScope(where,args,"w.dept_id",null);
        var rows=db.queryForList("""
                SELECT t.code,p.product_code productCode,p.product_name productName,w.warehouse_name warehouseName,
                       b.production_batch_no lot,b.expire_date expiry,t.instrument,t.remaining,t.used_qty usedQty,t.qc_qty qcQty,
                       t.opened_at openedAt,t.loaded_at loadedAt,r.capacity,r.trigger_point triggerPoint,
                       DATE_ADD(t.opened_at,INTERVAL r.open_hours HOUR) openExpiry,
                       DATE_ADD(t.loaded_at,INTERVAL r.machine_hours HOUR) machineExpiry,
                       NULLIF(%s,'9999-12-31 00:00:00') effectiveExpiry,
                       ROUND(COALESCE(i.unit_price,b.batch_unit_price)*t.used_qty/r.capacity,4) usedCost,
                       ROUND(COALESCE(i.unit_price,b.batch_unit_price)*t.qc_qty/r.capacity,4) qcCost,
                       i.item_id settlementItem
                  FROM reagent_bottle t JOIN reagent_batch r ON r.batch_id=t.batch_id
                  JOIN inventory_batch b ON b.batch_id=t.batch_id JOIN product p ON p.product_id=b.product_id
                  JOIN warehouse w ON w.warehouse_id=t.warehouse_id
                  LEFT JOIN settlement_bill_item i ON i.source_biz_type='reagent_bottle' AND i.source_biz_id=t.bottle_id
                """.formatted(EXPIRY)+where+" ORDER BY t.bottle_id DESC LIMIT 300",args.toArray());
        boolean admin=access.isUnrestricted();
        return Map.of("rows",rows,"canConfigure",admin,"rules",admin?db.queryForList("""
                SELECT p.product_code code,p.product_name productName,r.enabled,r.trigger_point triggerPoint,
                       r.capacity,r.open_hours openHours,r.machine_hours machineHours
                  FROM reagent_rule r JOIN product p ON p.product_id=r.product_id
                """):List.of());
    }

    public void execute(String action,Input c) {
        access.requirePermission("cold-chain-monitoring:write");
        require(c.code()!=null && !c.code().isBlank(),"请填写编码");
        if("configure".equals(action)) {
            if(!access.isUnrestricted())throw new AccessDeniedException("试剂配置需要全院权限");
            require(c.trigger()!=null && List.of("sign","open","load","use").contains(c.trigger()),"请选择结算时点");
            positive(c.quantity());
            require(c.openHours()>0 && c.machineHours()>0 && c.openHours()<=87600 && c.machineHours()<=87600,"请填写有效的开瓶和上机时长");
            var products=db.queryForList("""
                    SELECT product_id FROM product WHERE product_code=? AND deleted=0 AND status=1
                       AND is_high_value=0 AND is_quota_managed=0
                       AND (first_category LIKE '%试剂%' OR second_category LIKE '%试剂%' OR third_category LIKE '%试剂%')
                       FOR UPDATE
                    """,Long.class,c.code().trim());
            require(products.size()==1,"请选择启用的非定数、非高值试剂目录编码");
            db.update("""
                    INSERT INTO reagent_rule VALUES(?,?,?,?,?,?) ON DUPLICATE KEY UPDATE enabled=?,trigger_point=?,capacity=?,open_hours=?,machine_hours=?
                    """,products.get(0),c.enabled(),c.trigger(),c.quantity(),c.openHours(),c.machineHours(),
                    c.enabled(),c.trigger(),c.quantity(),c.openHours(),c.machineHours());
            audit.record("reagent_rule",action,products.get(0),c.code(),c.enabled()?"启用 "+c.trigger():"关闭");
            return;
        }
        require(c.requestKey()!=null && c.requestKey().matches("[a-zA-Z0-9_-]{12,64}"),"缺少有效操作流水号");
        var rows=db.queryForList("""
                SELECT t.*,b.product_id,b.status AS batchStatus,w.dept_id,r.trigger_point,(%s>NOW()) usable
                  FROM reagent_bottle t JOIN reagent_batch r ON r.batch_id=t.batch_id
                  JOIN inventory_batch b ON b.batch_id=t.batch_id JOIN warehouse w ON w.warehouse_id=t.warehouse_id
                 WHERE t.code=? AND w.status=1 AND w.deleted=0 FOR UPDATE
                """.formatted(EXPIRY),c.code().trim());
        require(rows.size()==1,"试剂瓶码不存在");
        var row=rows.get(0);
        long bottle=id(row,"bottle_id");
        access.requireDepartment(row.get("dept_id") instanceof Number d?d.longValue():null);
        var quantity=List.of("qc","use").contains(action)?positive(c.quantity()):BigDecimal.ZERO;
        String machine="load".equals(action)?Objects.toString(c.instrument(),"").trim():null;
        var old=db.queryForList("SELECT * FROM reagent_operation WHERE request_key=? FOR UPDATE",c.requestKey());
        if(!old.isEmpty()) {
            var done=old.get(0);
            require(id(done,"bottle_id")==bottle && action.equals(done.get("action_name"))
                    && id(done,"operator_id")==actors.current().userId() && quantity.compareTo((BigDecimal)done.get("quantity"))==0
                    && Objects.equals(machine,done.get("instrument")),"流水号已用于其他操作");
            return;
        }
        require("1".equals(String.valueOf(row.get("usable"))) || Boolean.TRUE.equals(row.get("usable")),"试剂已过期");
        require("1".equals(row.get("batchStatus").toString()) || Boolean.TRUE.equals(row.get("batchStatus")),"批次不可用");
        BigDecimal left=(BigDecimal)row.get("remaining");
        require(left.signum()>0,"该瓶试剂已用完");
        switch(action) {
            case "open" -> {
                require(row.get("opened_at")==null,"试剂已经开瓶");
                long event=stock.consumeLocked(id(row,"balance_id"),id(row,"warehouse_id"),id(row,"product_id"),id(row,"batch_id"),
                        BigDecimal.ONE,"department_consumption_out","reagent_bottle",bottle,"试剂开瓶转余量管理");
                db.update("UPDATE reagent_bottle SET opened_at=NOW(),issued_event=? WHERE bottle_id=?",event,bottle);
            }
            case "load" -> {
                require(row.get("opened_at")!=null && row.get("loaded_at")==null && !machine.isBlank() && machine.length()<=100,"请先开瓶并填写仪器，禁止重复上机");
                db.update("UPDATE reagent_bottle SET loaded_at=NOW(),instrument=? WHERE bottle_id=?",machine,bottle);
            }
            case "use","qc" -> {
                require(row.get("opened_at")!=null && (!"load".equals(row.get("trigger_point")) || row.get("loaded_at")!=null),"请先开瓶并按配置上机");
                require(left.compareTo(quantity)>=0,"试剂余量不足");
                String column="qc".equals(action)?"qc_qty":"used_qty";
                db.update("UPDATE reagent_bottle SET remaining=remaining-?,"+column+"="+column+"+? WHERE bottle_id=?",quantity,quantity,bottle);
            }
            default -> throw new IllegalArgumentException("不支持的操作");
        }
        boolean consume="use".equals(action)||"qc".equals(action);
        if((consume?"use":action).equals(row.get("trigger_point"))
                && db.queryForList("SELECT item_id FROM settlement_bill_item WHERE source_biz_type='reagent_bottle' AND source_biz_id=? FOR UPDATE",bottle).isEmpty())
            settlements.reagent(bottle);
        db.update("INSERT INTO reagent_operation(request_key,bottle_id,action_name,operator_id,quantity,instrument) VALUES(?,?,?,?,?,?)",
                c.requestKey(),bottle,action,actors.current().userId(),quantity,machine);
        audit.record("reagent_bottle",action,bottle,c.code(),"本次数量 "+quantity);
    }
    private static BigDecimal positive(BigDecimal value) {
        require(value!=null && value.signum()>0 && value.stripTrailingZeros().scale()<=4 && value.precision()-value.scale()<=11,"请填写正数，最多四位小数");
        return value;
    }
}
