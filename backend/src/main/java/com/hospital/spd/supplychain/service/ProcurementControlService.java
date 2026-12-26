package com.hospital.spd.supplychain.service;

import com.hospital.spd.common.OperatorContextProvider;
import com.hospital.spd.common.service.DocumentKind;
import com.hospital.spd.common.service.InventoryEventCommand;
import com.hospital.spd.common.service.InventoryEventService;
import com.hospital.spd.supplychain.SupplyChainSupport;
import com.hospital.spd.system.service.JobWatch;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import java.time.LocalDate;
import java.math.BigDecimal;
import java.util.*;

@Service
public class ProcurementControlService {
    public record Command(long id,long warehouse,String product,long low,long high,int days,String level,
                          String policy,long quantity,String reason,String reference,String mode,String location) {}
    private final JdbcTemplate db;
    private final SupplyChainSupport support;
    private final JobWatch watch;
    private final OperatorContextProvider actors;
    private final TransactionTemplate tx;
    private final InventoryEventService events;
    private final DepartmentRequisitionAccessService access;
    public ProcurementControlService(JdbcTemplate db,SupplyChainSupport support,JobWatch watch,OperatorContextProvider actors,
                                     PlatformTransactionManager manager,InventoryEventService events,
                                     DepartmentRequisitionAccessService access) {
        this.db=db; this.support=support; this.watch=watch; this.actors=actors; this.tx=new TransactionTemplate(manager);
        this.events=events;
        this.access=access;
    }
    static final String CENTRAL=" w.status=1 AND w.deleted=0 AND (w.warehouse_type='central' OR w.warehouse_type LIKE '%一级%' OR w.warehouse_type LIKE '%中心%') ";
    private static final String RULES="""
            SELECT r.*,w.warehouse_name,w.dept_id,p.product_code,p.supplier_id,
                   GREATEST(COALESCE(p.min_purchase_qty,1),1) AS step_qty,
                   COALESCE((SELECT SUM(b.available_qty) FROM inventory_balance b JOIN inventory_batch ib ON ib.batch_id=b.batch_id
                             WHERE b.product_id=r.product_id AND b.warehouse_id=r.warehouse_id
                               AND (ib.expire_date IS NULL OR ib.expire_date>=CURRENT_DATE)),0) qty,
                   (SELECT DATEDIFF(CURRENT_DATE,MAX(e.event_time)) FROM inventory_event e
                     WHERE e.warehouse_id=r.warehouse_id AND e.product_id=r.product_id) idle
              FROM procurement_rule r JOIN warehouse w ON w.warehouse_id=r.warehouse_id JOIN product p ON p.product_id=r.product_id
             WHERE p.deleted=0 AND p.status=1 AND p.purchase_stopped_at IS NULL AND
            """+CENTRAL;
    private static long n(Map<String,Object> row,String key) { return ((Number)row.get(key)).longValue(); }
    private static boolean stagnant(Map<String,Object> row) {
        return n(row,"qty")>0 && row.get("idle")!=null && n(row,"idle")>=n(row,"idle_days");
    }
    private void requirePurchasable(Long clearanceId) {
        require(!db.queryForList("""
                SELECT p.product_id FROM procurement_clearance c JOIN product p ON p.product_id=c.product_id
                 WHERE c.id=? AND p.deleted=0 AND p.status=1 AND p.purchase_stopped_at IS NULL FOR SHARE
                """,clearanceId).isEmpty(),"耗材已停采或不可采购");
    }
    private static void require(boolean ok,String message){if(!ok)throw new IllegalArgumentException(message);}
    private long actor(){
        var operator=actors.current();
        if (!operator.canViewAllData() || operator.userId()==null) throw new AccessDeniedException("需全院数据权限");
        return operator.userId();
    }
    @Scheduled(cron="0 15 4 * * *",zone="Asia/Shanghai")
    public void daily() {
        var day=LocalDate.now(java.time.ZoneId.of("Asia/Shanghai"));
        watch.run("purchase",day,()->scan(day));
    }
    public void scan(LocalDate day) {
        tx.executeWithoutResult(status->{
            for(var r:db.queryForList(RULES+" ORDER BY r.warehouse_id,r.product_id FOR UPDATE")) {
                if(n(r,"qty")>=n(r,"low_qty")) continue;
                long warehouse=n(r,"warehouse_id"),product=n(r,"product_id");
                if(!db.queryForList("SELECT 1 FROM procurement_scan WHERE run_day=? AND warehouse_id=? AND product_id=? FOR UPDATE",day,warehouse,product).isEmpty()) continue;
                long step=n(r,"step_qty");
                long quantity=((n(r,"high_qty")-n(r,"qty")+step-1)/step)*step;
                String demand=null;
                String result=stagnant(r)?r.get("risk_level")+" 滞销 "+r.get("policy"):"库存低于下限";
                if(!stagnant(r) || "warn".equals(r.get("policy")) || cleared(r,quantity)) {
                    demand=support.nextNo(DocumentKind.PURCHASE_DEMAND);
                    db.update("""
                            INSERT INTO purchase_demand(demand_no,demand_source,demand_status,dept_id,product_id,quantity,suggested_purchase_qty,remark,create_by)
                            VALUES (?,'stock_warning','draft',?,?,?,?,?,?)
                            """,demand,r.get("dept_id"),product,quantity,quantity,r.get("warehouse_name")+" "+result,actors.current().userId());
                }
                db.update("INSERT INTO procurement_scan VALUES(?,?,?,?,?)",day,warehouse,product,demand,result);
            }
        });
    }
    private boolean cleared(Map<String,Object> row,long quantity) {
        return "review".equals(row.get("policy")) && db.update("""
                UPDATE procurement_clearance SET state='used' WHERE kind='stagnant' AND state='approved'
                   AND warehouse_id=? AND product_id=? AND supplier_id=? AND quantity>=? ORDER BY id LIMIT 1
                """,row.get("warehouse_id"),row.get("product_id"),row.get("supplier_id"),quantity)==1;
    }
    @Transactional
    public List<String> check(String code,BigDecimal quantity,Long warehouse) {
        List<String> warnings=new ArrayList<>();
        for(var r:db.queryForList(RULES+" AND p.product_code=? AND (? IS NULL OR r.warehouse_id=?) FOR UPDATE",code,warehouse,warehouse)) {
            if(!stagnant(r))continue;
            String note=r.get("warehouse_name")+" "+code+" "+r.get("risk_level")+" 滞销再采购";
            if("warn".equals(r.get("policy"))) {
                support.writeAudit("procurement_rule","warn",n(r,"product_id"),code,note);
                warnings.add(note);
            } else require(cleared(r,quantity.longValueExact()),note+"，已限制或尚未审批");
        }
        return warnings;
    }

    public Map<String,Object> list(boolean shelf) {
        actor();
        var warehouses=db.queryForList("SELECT w.warehouse_id id,w.warehouse_name name,w.separate_receipt,s.mode,l.location_code FROM warehouse w LEFT JOIN warehouse_putaway_rule s ON s.warehouse_id=w.warehouse_id LEFT JOIN warehouse_location l ON l.location_id=s.location_id WHERE "+CENTRAL);
        if(shelf)return Map.of("warehouses",warehouses,"tasks",db.queryForList("""
                SELECT t.*,IF(t.completed_at IS NOT NULL,0,t.quantity-COALESCE((SELECT SUM(quantity) FROM putaway_allocation a WHERE a.batch_id=t.batch_id),0)) remaining,
                       w.warehouse_name,p.product_code,p.is_high_value+0 high_value,b.system_batch_no,l.location_code
                  FROM warehouse_putaway t JOIN inventory_batch b ON b.batch_id=t.batch_id
                  JOIN product p ON p.product_id=b.product_id JOIN warehouse w ON w.warehouse_id=t.warehouse_id
                  LEFT JOIN warehouse_location l ON l.location_id=t.location_id
                 ORDER BY t.completed_at IS NULL DESC,t.batch_id DESC LIMIT 500
                """),"refusals",db.queryForList("""
                SELECT i.item_id,r.receiving_no,r.warehouse_id,p.product_code,w.warehouse_name,f.outcome,f.reference_no,
                       IF(r.receiving_status='rejected',i.quantity,i.unqualified_quantity) rejected
                  FROM receiving_order_item i JOIN receiving_order r USING(receiving_order_id)
                  JOIN product p ON p.product_id=i.product_id JOIN warehouse w ON w.warehouse_id=r.warehouse_id
                  LEFT JOIN receipt_refusal f ON f.item_id=i.item_id
                 WHERE r.receiving_status='rejected' OR (r.receiving_status='approved' AND i.unqualified_quantity>0)
                 ORDER BY f.outcome IS NULL DESC,i.item_id DESC LIMIT 500
                """));
        return Map.of("warehouses",warehouses,"rules",db.queryForList(RULES),
                "scans",db.queryForList("SELECT a.*,w.warehouse_name,p.product_code FROM procurement_scan a JOIN warehouse w ON w.warehouse_id=a.warehouse_id JOIN product p ON p.product_id=a.product_id ORDER BY run_day DESC LIMIT 300"),
                "requests",db.queryForList("SELECT a.*,w.warehouse_name,p.product_code FROM procurement_clearance a JOIN warehouse w ON w.warehouse_id=a.warehouse_id JOIN product p ON p.product_id=a.product_id ORDER BY a.id DESC"));
    }
    @Transactional
    public Map<String,Object> change(boolean shelf,String action,Command c) {
        long user=actor();
        require((shelf?List.of("mode","complete","allocate","exception","separate","combined","closed","redeliver","repool"):List.of("rule","urgent","stagnant","approve","ship")).contains(action),"操作无效");
        boolean exception="exception".equals(action);
        if(exception) {
            try { access.requirePermission("warehouse-putaway:exception"); }
            catch(AccessDeniedException denied) { throw new AccessDeniedException("缺少待上架特批权限",denied); }
            require(c.reason()!=null && !c.reason().isBlank() && c.reason().length()<=200,"请填写待上架特批理由（不超过200字）");
        }
        if(List.of("mode","rule","urgent","stagnant","separate","combined").contains(action))
            require(!db.queryForList("SELECT warehouse_id FROM warehouse w WHERE "+CENTRAL+" AND warehouse_id=? FOR SHARE",c.warehouse()).isEmpty(),"请选择启用一级库");
        if(shelf) {
            if(List.of("separate","combined").contains(action)) {
                db.update("UPDATE warehouse SET separate_receipt=? WHERE warehouse_id=?","separate".equals(action),c.warehouse());
            } else if(List.of("closed","redeliver","repool").contains(action)) {
                var row=db.queryForMap("""
                        SELECT i.product_id,r.receiving_no,w.dept_id,
                               IF(r.receiving_status='rejected',i.quantity,i.unqualified_quantity) refused
                          FROM receiving_order_item i JOIN receiving_order r USING(receiving_order_id)
                          JOIN warehouse w ON w.warehouse_id=r.warehouse_id
                         WHERE i.item_id=? AND r.warehouse_id=? AND r.receiving_status IN ('approved','rejected') FOR UPDATE
                        """,c.id(),c.warehouse());
                var qty=(BigDecimal)row.get("refused");
                require(qty.signum()>0 && db.queryForList("SELECT item_id FROM receipt_refusal WHERE item_id=? FOR UPDATE",c.id()).isEmpty(),"无拒收或已经处理");
                String ref=null;
                if("repool".equals(action)) {
                    ref=support.nextNo(DocumentKind.PURCHASE_DEMAND);
                    db.update("""
                            INSERT INTO purchase_demand(demand_no,demand_source,demand_status,dept_id,product_id,quantity,suggested_purchase_qty,remark,create_by)
                            VALUES (?,'shortage','draft',?,?,?,?,?,?)
                            """,ref,row.get("dept_id"),row.get("product_id"),qty,qty,"拒收回池 "+row.get("receiving_no"),user);
                } else if("redeliver".equals(action)) {
                    ref=c.reference();
                    require(ref!=null && !ref.isBlank() && ref.length()<=80,"请输入补送凭证号");
                }
                db.update("INSERT INTO receipt_refusal(item_id,outcome,quantity,reference_no,operator_id) VALUES(?,?,?,?,?)",c.id(),action,qty,ref,user);
            } else if("mode".equals(action)) {
                require(c.mode()!=null && List.of("direct","later","none").contains(c.mode()),"请选择上架方式");
                Long location="direct".equals(c.mode())?location(c.warehouse(),c.location(),null,false):null;
                db.update("INSERT INTO warehouse_putaway_rule VALUES(?,?,?) ON DUPLICATE KEY UPDATE mode=?,location_id=?",c.warehouse(),c.mode(),location,c.mode(),location);
            } else {
                var task=db.queryForMap("""
                        SELECT t.*,b.product_id,p.is_high_value+0 high_value
                          FROM warehouse_putaway t JOIN inventory_batch b ON b.batch_id=t.batch_id
                          JOIN product p ON p.product_id=b.product_id WHERE t.batch_id=? FOR UPDATE
                        """,c.id());
                require(task.get("completed_at")==null,"已完成上架");
                require(task.get("freeze_event_id")==null,"待上架库存已冻结，禁止上架或特批拣货");
                boolean high=n(task,"high_value")!=0;
                require(!exception || !high,"仅低值散货允许待上架特批");
                long location=location(n(task,"warehouse_id"),c.location(),n(task,"product_id"),exception);
                long left=n(task,"quantity")-db.queryForObject("SELECT COALESCE(SUM(quantity),0) FROM putaway_allocation WHERE batch_id=? FOR UPDATE",Long.class,c.id());
                boolean partial="allocate".equals(action) || exception;
                long qty=partial?c.quantity():left;
                require(qty>0 && qty<=left && n(task,"warehouse_id")==c.warehouse(),"库房或上架数量错误");
                String ref=partial?c.reference():"complete-"+c.id();
                require(ref!=null && !ref.isBlank() && ref.length()<=80,"请提供上架流水号");
                require(!partial || !ref.strip().matches("(?i)(complete|direct)-[0-9]+"),"请勿使用系统保留的上架流水号");
                require(db.queryForList("SELECT allocation_id FROM putaway_allocation WHERE request_no=? FOR UPDATE",ref).isEmpty(),"上架请求已处理");
                allocate(c.id(),c.warehouse(),n(task,"product_id"),n(task,"balance_id"),location,
                        BigDecimal.valueOf(qty),user,ref,true,high,exception?c.reason().strip():null);
                if(qty==left) db.update("UPDATE warehouse_putaway SET completed_at=NOW(),location_id=? WHERE batch_id=?",location,c.id());
            }
        } else if("approve".equals(action)) {
            requirePurchasable(c.id());
            require(db.update("UPDATE procurement_clearance SET state='approved',reviewer=? WHERE id=? AND applicant<>? AND state='pending'",user,c.id(),user)==1,"申请已处理或不能自审");
        } else if("ship".equals(action)) {
            requirePurchasable(c.id());
            require(c.quantity()>0 && c.reference()!=null && !c.reference().isBlank() && c.reference().length()<=80,"请填写发货凭证及数量");
            require(db.update("UPDATE procurement_clearance SET shipped=shipped+? WHERE id=? AND state='approved' AND kind='urgent' AND quantity-shipped>=?",c.quantity(),c.id(),c.quantity())==1,"医院未批准或发货数量超限");
            db.update("INSERT INTO procurement_dispatch(clearance_id,reference_no,quantity) VALUES(?,?,?)",c.id(),c.reference().trim(),c.quantity());
        } else {
            var products=db.queryForList("SELECT product_id,supplier_id FROM product WHERE product_code=? AND deleted=0 AND status=1 AND purchase_stopped_at IS NULL FOR SHARE",c.product());
            require(products.size()==1,"院内耗材编码无效");
            var product=products.get(0);
            if("rule".equals(action)) {
                require(c.low()>=0 && c.high()>=c.low() && c.days()>0 && c.level()!=null && List.of("低","中","高").contains(c.level())
                        && c.policy()!=null && List.of("warn","block","review").contains(c.policy()),"请核对上下限及滞销规则");
                db.update("""
                        INSERT INTO procurement_rule VALUES(?,?,?,?,?,?,?) ON DUPLICATE KEY UPDATE
                        low_qty=?,high_qty=?,idle_days=?,risk_level=?,policy=?
                        """,c.warehouse(),product.get("product_id"),c.low(),c.high(),c.days(),c.level(),c.policy(),c.low(),c.high(),c.days(),c.level(),c.policy());
            } else {
                require(product.get("supplier_id")!=null && c.quantity()>0 && c.reason()!=null && !c.reason().isBlank() && c.reason().length()<=500,"请确认供应商、申请数量和原因");
                db.update("INSERT INTO procurement_clearance(kind,warehouse_id,product_id,supplier_id,quantity,applicant,reason) VALUES(?,?,?,?,?,?,?)",
                        action,c.warehouse(),product.get("product_id"),product.get("supplier_id"),c.quantity(),user,c.reason());
            }
        }
        support.writeAudit("procurement_control",action,c.id(),Long.toString(c.warehouse()),exception?
                "待上架特批，货位 "+c.location()+"，数量 "+c.quantity()+"，流水 "+c.reference()+"，理由 "+c.reason():"采购及上架控制 "+action);
        return list(shelf);
    }
    private long location(long warehouse,String code,Long product,boolean exception) {
        var ids=db.queryForList("""
                SELECT location_id FROM warehouse_location WHERE warehouse_id=? AND location_code=?
                   AND deleted=0 AND status=1 AND (? IS NULL OR product_id IS NULL OR product_id=?)
                   AND location_type NOT REGEXP '待验|待检|隔离|不合格|quarantine|pending|reject'
                   AND (location_type IN ('待上架','staging'))=? FOR UPDATE
                """,Long.class,warehouse,code,product,product,exception);
        require(ids.size()==1,exception?"请选择本库有效待上架货位":"货位无效或不匹配，常规上架不可使用待上架货位");
        return ids.get(0);
    }

    private void allocate(long batch,long warehouse,long product,long source,long location,
                          BigDecimal qty,long operator,String ref,boolean locked,boolean high,String reason) {
        com.hospital.spd.common.QuantityRules.positive(qty,"上架数量");
        // Lock the bin before counting occupancy so concurrent arrivals cannot exceed its capacity.
        var bins=db.queryForList("""
                SELECT l.capacity_limit,l.location_code FROM warehouse_location l
                  JOIN warehouse w ON w.warehouse_id=l.warehouse_id
                 WHERE l.location_id=? AND l.warehouse_id=? AND l.deleted=0 AND l.status=1
                   AND (l.product_id IS NULL OR l.product_id=?)
                   AND l.location_type NOT REGEXP '待验|待检|隔离|不合格|quarantine|pending|reject'
                   AND (l.location_type IN ('待上架','staging'))=?
                   AND w.deleted=0 AND w.status=1 FOR UPDATE OF l
                """,location,warehouse,product,reason!=null);
        require(bins.size()==1,"上架货位已停用、不在合格区或与商品不匹配");
        if(!high && bins.get(0).get("capacity_limit") instanceof BigDecimal capacity && capacity.signum()>0) {
            var used=db.queryForList("""
                    SELECT available_qty+locked_qty+isolated_qty+in_transit_qty
                      FROM inventory_balance WHERE warehouse_id=? AND location_id=? FOR UPDATE
                    """,BigDecimal.class,warehouse,location).stream().reduce(BigDecimal.ZERO,BigDecimal::add);
            require(used.add(qty).compareTo(capacity)<=0,"超过货位容量上限");
        }
        // The high-value trace registry still owns individual units on the unlocated balance.
        if(high && !locked) return;
        db.update("""
                INSERT INTO putaway_allocation(batch_id,location_id,quantity,operator_id,request_no,exception_reason)
                VALUES(?,?,?,?,?,?)
                """,batch,location,qty,operator,ref,reason);
        if(high) {
            support.releaseLockedToAvailable(source,qty);
            return;
        }
        long allocation=db.queryForObject("SELECT LAST_INSERT_ID()",Long.class);
        String bucket=locked?"locked_qty":"available_qty";
        require(db.update("UPDATE inventory_balance SET "+bucket+"="+bucket+"-? WHERE balance_id=?"
                        +" AND warehouse_id=? AND product_id=? AND batch_id=? AND location_id IS NULL AND "+bucket+">=?",
                qty,source,warehouse,product,batch,qty)==1,"待上架库存已变化，请刷新后重试");
        db.update("""
                INSERT INTO inventory_balance(warehouse_id,product_id,batch_id,location_id,available_qty)
                VALUES(?,?,?,?,?) ON DUPLICATE KEY UPDATE available_qty=available_qty+?
                """,warehouse,product,batch,location,qty,qty);
        long target=db.queryForObject("""
                SELECT balance_id FROM inventory_balance
                 WHERE warehouse_id=? AND product_id=? AND batch_id=? AND location_id=? FOR UPDATE
                """,Long.class,warehouse,product,batch,location);
        String remark=(reason==null?"上架至货位 ":"待上架特批至货位 ")+bins.get(0).get("location_code")+"，流水 "+ref;
        putawayEvent(source,null,warehouse,product,batch,allocation,qty.negate(),remark);
        putawayEvent(target,location,warehouse,product,batch,allocation,qty,remark);
    }

    private void putawayEvent(long balance,Long location,long warehouse,long product,long batch,
                              long allocation,BigDecimal change,String remark) {
        BigDecimal available=db.queryForObject("SELECT available_qty FROM inventory_balance WHERE balance_id=?",
                BigDecimal.class,balance);
        long event=events.record(new InventoryEventCommand(
                change.signum()>0?"warehouse_putaway_in":"warehouse_putaway_out","putaway_allocation",
                allocation,warehouse,product,batch,change,available,remark,List.of(),location,null));
        db.update("UPDATE inventory_balance SET last_event_id=? WHERE balance_id=?",event,balance);
    }
    // The caller holds the receiving header and item locks throughout acceptance.
    @Transactional
    public void completeUrgent(long receipt,long warehouse,long supplier,String reference,boolean rejectAll) {
        var matches=db.queryForList("""
                SELECT d.id,c.product_id,c.applicant,c.reviewer
                  FROM procurement_dispatch d JOIN procurement_clearance c ON c.id=d.clearance_id
                 WHERE d.reference_no=? AND c.warehouse_id=? AND c.supplier_id=?
                   AND c.kind='urgent' AND c.state='approved' FOR UPDATE
                """,reference.substring(5).trim(),warehouse,supplier);
        require(matches.size()==1,"未找到匹配的已批准紧急发货凭证");
        var dispatch=matches.get(0);
        var totals=db.queryForMap("""
                SELECT SUM(quantity) delivered,SUM(qualified_quantity) accepted,
                       SUM(ROUND(qualified_quantity * unit_price,2)) amount,COUNT(DISTINCT product_id) products,MIN(product_id) product_id
                  FROM receiving_order_item WHERE receiving_order_id=?
                """,receipt);
        require(n(totals,"products")==1 && n(totals,"product_id")==n(dispatch,"product_id"),"紧急配送商品不符");
        long accepted=rejectAll?0:n(totals,"accepted"), rejected=n(totals,"delivered")-accepted;
        long id=n(dispatch,"id");
        if(rejected>0) require(db.update("""
                UPDATE procurement_dispatch SET rejected_qty=rejected_qty+?
                 WHERE id=? AND quantity-received-rejected_qty>=?
                """,rejected,id,rejected)==1,"超过该发货凭证剩余数量");
        Long purchase=null;
        if(accepted>0) {
            String no=support.nextNo(DocumentKind.PURCHASE_ORDER);
            db.update("""
                    INSERT INTO purchase_order(order_no,supplier_id,order_source,order_status,total_amount,
                           create_by,approve_by,approve_time,close_time,receiving_warehouse_id)
                    VALUES (?,?,'urgent','closed',?,?,?,NOW(),NOW(),?)
                    """,no,supplier,totals.get("amount"),dispatch.get("applicant"),dispatch.get("reviewer"),warehouse);
            purchase=db.queryForObject("SELECT purchase_order_id FROM purchase_order WHERE order_no=?",Long.class,no);
            db.update("""
                    INSERT INTO purchase_order_item(purchase_order_id,product_id,quantity,unit,estimated_unit_price,amount,received_quantity)
                    SELECT ?,r.product_id,SUM(r.qualified_quantity),p.unit,r.unit_price,SUM(r.amount),SUM(r.qualified_quantity)
                      FROM receiving_order_item r JOIN product p ON p.product_id=r.product_id
                     WHERE r.receiving_order_id=? AND r.qualified_quantity>0 GROUP BY r.product_id,p.unit,r.unit_price
                    """,purchase,receipt);
            require(db.update("UPDATE receiving_order SET purchase_order_id=? WHERE receiving_order_id=? AND purchase_order_id IS NULL",
                    purchase,receipt)==1,"紧急配送已关联采购单");
            support.writeAudit("purchase_order","urgent_receipt",purchase,no,"紧急验收补单，收货ID "+receipt+"，合格 "+accepted+"，拒收 "+rejected);
        }
        db.update("INSERT INTO urgent_receiving_order(receiving_order_id,dispatch_id,purchase_order_id,accepted_qty,rejected_qty) VALUES(?,?,?,?,?)",
                receipt,id,purchase,accepted,rejected);
    }

    @Transactional
    public void receipt(long warehouse,long product,long batch,BigDecimal qty,long supplier,String reference) {
        registerDispatch(warehouse,product,batch,qty,supplier,reference);
        applyPutaway(warehouse,product,batch,qty);
    }

    @Transactional
    public void registerDispatch(long warehouse,long product,long batch,BigDecimal qty,long supplier,String reference) {
        if(reference!=null && reference.startsWith("紧急配送#")) {
            String key=reference.substring(5).trim();
            var dispatches=db.queryForList("SELECT * FROM procurement_dispatch WHERE reference_no=? FOR UPDATE",key);
            require(dispatches.size()==1,"未找到已批准的发货凭证");
            long id=n(dispatches.get(0),"clearance_id");
            require(db.update("UPDATE procurement_clearance SET received=received+? WHERE id=? AND warehouse_id=? AND supplier_id=? AND product_id=? AND state='approved' AND shipped-received>=?",
                    qty,id,warehouse,supplier,product,qty)==1,"紧急配送范围或数量不符");
            long dispatch=n(dispatches.get(0),"id");
            require(db.update("UPDATE procurement_dispatch SET received=received+? WHERE id=? AND quantity-received-rejected_qty>=?",qty,dispatch,qty)==1,"超过该发货凭证剩余数量");
            db.update("INSERT INTO procurement_receipt VALUES(?,?,?,?)",batch,id,dispatch,qty);
        }
    }

    private void applyPutaway(long warehouse,long product,long batch,BigDecimal qty) {
        var policies=db.queryForList("SELECT mode,location_id FROM warehouse_putaway_rule WHERE warehouse_id=? FOR SHARE",warehouse);
        if(policies.isEmpty() || "none".equals(policies.get(0).get("mode"))) return;
        var policy=policies.get(0);
        var balance=db.queryForObject("SELECT balance_id FROM inventory_balance WHERE warehouse_id=? AND batch_id=? AND location_id IS NULL FOR UPDATE",Long.class,warehouse,batch);
        boolean later="later".equals(policy.get("mode"));
        if(later) require(db.update("UPDATE inventory_balance SET available_qty=available_qty-?,locked_qty=locked_qty+? WHERE balance_id=? AND available_qty>=?",qty,qty,balance,qty)==1,"上架锁定失败");
        else {
            require("direct".equals(policy.get("mode")) && policy.get("location_id")!=null,"默认货位未配置");
            Long operator=actors.current().userId();
            require(operator!=null,"直接上架需记录操作人员");
            boolean high=db.queryForObject("SELECT is_high_value+0 FROM product WHERE product_id=? FOR SHARE",Integer.class,product)!=0;
            allocate(batch,warehouse,product,balance,n(policy,"location_id"),qty,operator,"direct-"+batch,false,high,null);
        }
        db.update("INSERT INTO warehouse_putaway(batch_id,warehouse_id,balance_id,quantity,location_id,completed_at) VALUES(?,?,?,?,?,IF(?,NULL,NOW()))",batch,warehouse,balance,qty,policy.get("location_id"),later);
    }
}
