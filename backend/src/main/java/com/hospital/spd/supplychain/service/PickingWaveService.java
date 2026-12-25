package com.hospital.spd.supplychain.service;

import com.hospital.spd.supplychain.SupplyChainSupport;
import com.hospital.spd.common.service.DocumentKind;
import com.hospital.spd.masterdata.service.CampusSupplyPolicy;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.util.*;
import java.math.BigDecimal;

@Service
public class PickingWaveService {
    private final JdbcTemplate db;
    private final SupplyChainSupport support;
    private final DepartmentRequisitionAccessService access;
    private final OperationalDeliveryModule delivery;
    public PickingWaveService(JdbcTemplate db,SupplyChainSupport support,DepartmentRequisitionAccessService access,
                              OperationalDeliveryModule delivery){
        this.db=db;this.support=support;this.access=access;this.delivery=delivery;
    }
    public record Change(String taskNo,Long sourceWarehouseId,List<Long> itemIds) {}
    public record Expected(long itemId, BigDecimal remainingQty, String waveNo) {}
    public record Scan(long sourceWarehouseId, String productCode, String itemType, List<Expected> lines,
                       List<String> codes, BigDecimal quantity) {}

    /** Lock by key, then use the scoped queue's approval order. A failed split rolls back every reservation. */
    @Transactional(isolation=org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    public Map<String,Object> allocate(Scan scan) {
        access.requirePermission("department-requisition:pick");
        check(support.operatorId()!=null,"请重新登录");
        check(scan.lines()!=null && !scan.lines().isEmpty() && scan.lines().size()<=100,"请选择1至100条待拣明细");
        var expected=new TreeMap<Long,Expected>();
        for (var line:scan.lines()) {
            check(line!=null && line.remainingQty()!=null && expected.put(line.itemId(),line)==null,"待拣明细缺失或重复");
        }
        check(scan.codes()!=null && !scan.codes().isEmpty() && scan.codes().size()<=500,"请扫描1至500个实物码");
        var codes=new ArrayList<String>();
        for (String code:scan.codes()) {
            check(code!=null && !code.isBlank() && code.length()<=256 && !codes.contains(code.trim()),"实物码为空、过长或重复");
            codes.add(code.trim());
        }
        boolean loose="loose".equals(scan.itemType());
        boolean pack="quota_package".equals(scan.itemType());
        check(loose || pack || "unique_code".equals(scan.itemType()) || "high_value".equals(scan.itemType()),"拣货类型无效");
        if (loose) {
            com.hospital.spd.common.QuantityRules.positive(scan.quantity(),"拣货数量");
            check(codes.size()==1 && codes.get(0).equals(scan.productCode()),"扫描的耗材编码与所选明细不符");
        } else check(scan.quantity()==null,"请按实物码拣货，不能手填数量");
        for (Long item:expected.keySet()) {
            var locked=db.queryForList("""
                    SELECT i.item_id FROM department_requisition_item i
                    JOIN department_requisition r ON r.requisition_id=i.requisition_id
                    WHERE i.item_id=? AND r.source_warehouse_id=? FOR UPDATE
                    """,Long.class,item,scan.sourceWarehouseId());
            check(locked.size()==1,"明细已变更，请刷新");
            delivery.requireWaveClaim(item);
        }
        @SuppressWarnings("unchecked")
        var queue=(List<Map<String,Object>>)delivery.pickingRequisitions(Map.of()).get("rows");
        var lines=queue.stream().filter(row->expected.containsKey(id(row,"itemId"))).toList();
        check(lines.size()==expected.size(),"可拣明细已变化，请刷新后核对");
        var first=lines.get(0);
        BigDecimal unit=pack?(BigDecimal)first.get("packageQuantity"):BigDecimal.ONE;
        com.hospital.spd.common.QuantityRules.positive(unit,"每包数量");
        BigDecimal total=loose?scan.quantity():unit.multiply(BigDecimal.valueOf(codes.size()));
        BigDecimal capacity=BigDecimal.ZERO;
        for (var row:lines) {
            long item=id(row,"itemId");
            var snapshot=expected.get(item);
            BigDecimal available=(BigDecimal)row.get("remainingQty");
            check(Objects.equals(scan.productCode(),row.get("productCode")) && scan.itemType().equals(row.get("itemType"))
                    && Objects.equals(snapshot.waveNo(),row.get("waveNo")) && snapshot.remainingQty().compareTo(available)==0,
                    "耗材、波次或待拣数量已变化，请刷新后核对");
            if(pack) {
                for (String key:List.of("templateId","templateVersion","packageQuantity","packageUnit"))
                    check(Objects.equals(first.get(key),row.get(key)),"定数包模板或规格不一致");
                check(available.remainder(unit).signum()==0,"待拣量不满足整包要求");
            }
            capacity=capacity.add(available);
        }
        check(capacity.compareTo(total)>=0,"扫描数量超过可拣总量，本次未分摊");
        BigDecimal left=total;
        int offset=0;
        var allocations=new ArrayList<Map<String,Object>>();
        var usedTraces=new HashSet<Long>();
        for (var row:lines) {
            if(left.signum()==0) break;
            long item=id(row,"itemId");
            BigDecimal take=left.min((BigDecimal)row.get("remainingQty"));
            var body=new HashMap<String,Object>();
            body.put("requisitionNo",row.get("requisitionNo"));
            body.put("itemId",item);
            body.put("warehouseName",row.get("sourceWarehouseName"));
            Map<String,Object> result;
            if(loose) {
                body.put("quantity",take);
                result=delivery.confirmLoosePicking(body);
            } else {
                int count=take.divideToIntegralValue(unit).intValueExact();
                var assigned=codes.subList(offset,offset+count);
                if(pack) {
                    body.put("labelNos",assigned);
                    result=delivery.confirmPicking(body);
                } else {
                    var traces=new ArrayList<Long>();
                    for (String code:assigned) {
                        var ids=db.queryForList("""
                                SELECT trace_code_id FROM udi_trace_code
                                 WHERE trace_scope='high_value' AND product_code=? AND (unique_code=? OR udi_code=?)
                                """,Long.class,scan.productCode(),code,code);
                        check(ids.size()==1 && usedTraces.add(ids.get(0)),"实物码重复或无法唯一定位高值耗材");
                        traces.add(ids.get(0));
                    }
                    result=delivery.confirmHighValuePicking(item,traces);
                }
                offset+=count;
            }
            left=left.subtract(take);
            allocations.add(Map.of("itemId",item,"requisitionNo",row.get("requisitionNo"),"quantity",take,
                    "deliveryNo",result.get("deliveryNo")));
            support.writeAudit("picking_wave","allocate",item,result.get("deliveryNo").toString(),"汇总拣货分摊至 "+row.get("requisitionNo")+" 数量 "+take);
        }
        check(left.signum()==0,"扫描数量超过可拣总量，本次未分摊");
        return Map.of("quantity",total,"allocations",allocations);
    }
    private static void check(boolean ok,String message){if(!ok)throw new IllegalArgumentException(message);}
    private static long id(Map<String,Object> row,String key){return ((Number)row.get(key)).longValue();}
    private static final String TASKS="""
            SELECT t.task_id,t.target_dept_id,t.target_warehouse_id,t.product_id,t.task_no taskNo,
                   d.dept_name deptName,w.warehouse_name warehouseName,p.product_code productCode,p.product_name productName,
                   t.replenish_qty-t.fulfilled_qty remainingQty,p.unit,p.purchase_price,
                   CASE WHEN p.is_high_value=1 THEN 'unique_code' WHEN p.is_quota_managed=1 THEN 'quota_package' ELSE 'loose' END modeName
              FROM shortage_replenishment_task t JOIN product p ON p.product_id=t.product_id AND p.status=1 AND p.deleted=0
              JOIN warehouse w ON w.warehouse_id=t.target_warehouse_id AND w.status=1 AND w.deleted=0
              JOIN sys_dept d ON d.dept_id=t.target_dept_id AND d.status=1 AND d.deleted=0
             WHERE t.status='pending_replenish' AND t.replenish_qty>t.fulfilled_qty AND NOT EXISTS
                 (SELECT 1 FROM department_requisition_item existing WHERE existing.shortage_task_id=t.task_id)
            """;
    public Map<String,Object> list(){
        access.requirePermission("department-requisition:pick");
        var sql=new StringBuilder(TASKS);
        List<Object> args=new ArrayList<>();
        access.appendScope(sql,args,"d.dept_id",null);
        var tasks=db.queryForList(sql+" ORDER BY t.task_id",args.toArray());
        var sources=db.queryForList("SELECT source.warehouse_id id,source.warehouse_name name FROM warehouse source "+CampusSupplyPolicy.SOURCE);
        return Map.of("tasks",tasks,"sources",sources,"lines",delivery.pickingRequisitions(Map.of()).get("rows"));
    }
    @Transactional
    public Map<String,Object> change(String action,Change input){
        access.requirePermission("department-requisition:pick");
        if("bind".equals(action)) bind(input);
        else {
            check(Set.of("create","claim","release").contains(action),"未知波次操作");
            check(input.itemIds()!=null && !input.itemIds().isEmpty() && input.itemIds().size()<=100
                    && input.itemIds().stream().allMatch(Objects::nonNull),"请选择一至一百条明细");
            var ids=new TreeSet<>(input.itemIds());
            check(ids.size()==input.itemIds().size(),"明细重复");
            String wave="W-"+UUID.randomUUID();
            Long source=null;
            for(long item:ids) {
                var lines=db.queryForList("""
                    SELECT r.dept_id,r.source_warehouse_id,r.requisition_no,i.wave_no
                      FROM department_requisition_item i JOIN department_requisition r ON r.requisition_id=i.requisition_id
                     WHERE i.item_id=? AND r.status IN ('approved','partial_picked') FOR UPDATE
                    """,item);
                check(lines.size()==1,"明细不可拣货");
                var row=lines.get(0);
                access.requireDepartment(id(row,"dept_id"));
                RequisitionRoute.lock(db,row.get("requisition_no").toString());
                if("create".equals(action)){
                    if(source==null)source=id(row,"source_warehouse_id");
                    check(source==id(row,"source_warehouse_id"),"同一波次须选择同一供货库");
                    check(db.update("UPDATE department_requisition_item SET wave_no=? WHERE item_id=? AND wave_no IS NULL",wave,item)==1,"明细已经组波");
                } else {
                    wave=(String)row.get("wave_no");
                    check(wave!=null,"该明细未组波");
                    if("claim".equals(action))
                        check(db.update("UPDATE department_requisition_item SET wave_owner=? WHERE item_id=? AND wave_owner IS NULL",support.operatorId(),item)==1,"明细已认领");
                    else check(db.update("UPDATE department_requisition_item SET wave_owner=NULL WHERE item_id=? AND wave_owner=?",item,support.operatorId())==1,"仅本人可释放认领");
                }
                support.writeAudit("picking_wave",action,item,wave,"拣货明细 "+item);
            }
        }
        return list();
    }
    private void bind(Change input){
        check(input.sourceWarehouseId()!=null,"请选择供货库");
        var tasks=db.queryForList(TASKS+" AND t.task_no=? FOR UPDATE",input.taskNo());
        check(tasks.size()==1,"补货任务已绑定、未确认或已完成");
        var row=tasks.get(0);
        long dept=id(row,"target_dept_id"),product=id(row,"product_id");
        access.requireDepartment(dept);
        var qty=(BigDecimal)row.get("remainingQty");
        String no=support.nextNo(DocumentKind.DEPARTMENT_REQUISITION);
        db.update("""
                INSERT INTO department_requisition(requisition_no,dept_id,warehouse_id,source_warehouse_id,requisition_type,
                    status,applicant_id,approve_time) VALUES (?,?,?,?,'normal','approved',?,NOW())
                """,no,dept,row.get("target_warehouse_id"),input.sourceWarehouseId(),support.operatorId());
        long req=db.queryForObject("SELECT requisition_id FROM department_requisition WHERE requisition_no=?",Long.class,no);
        Map<String,Object> template=Map.of();
        BigDecimal count=null;
        if("quota_package".equals(row.get("modeName"))){
            var templates=db.queryForList("""
                    SELECT q.template_id,q.version_no,i.quantity,i.unit FROM quota_package_template q
                      JOIN quota_package_template_item i ON i.template_id=q.template_id AND i.deleted=0
                     WHERE i.product_id=? AND q.status=1 AND q.is_current=1 AND q.deleted=0 AND (q.dept_id IS NULL OR q.dept_id=?)
                       AND i.quantity>0 AND MOD(?,i.quantity)=0 ORDER BY q.dept_id IS NULL FOR SHARE
                    """,product,dept,qty);
            check(templates.size()==1,"未匹配到唯一整包模板，请核对模板和补货数量");
            template=templates.get(0);
            count=qty.divideToIntegralValue((BigDecimal)template.get("quantity"));
        }
        var price=Objects.requireNonNullElse((BigDecimal)row.get("purchase_price"),BigDecimal.ZERO);
        db.update("""
                INSERT INTO department_requisition_item(requisition_id,product_id,quantity,item_type,unit,unit_price,amount,
                    shortage_task_id,quota_template_id,quota_template_version,quota_package_quantity,quota_package_unit,requested_package_count)
                VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?)
                """,req,product,qty,row.get("modeName"),row.get("unit"),price,price.multiply(qty).setScale(2,java.math.RoundingMode.HALF_UP),row.get("task_id"),
                template.get("template_id"),template.get("version_no"),template.get("quantity"),template.get("unit"),count);
        RequisitionRoute.lock(db,no);
        support.writeAudit("shortage_replenishment_task","bind",id(row,"task_id"),input.taskNo(),"独立补货进入拣货 "+no);
    }
}
