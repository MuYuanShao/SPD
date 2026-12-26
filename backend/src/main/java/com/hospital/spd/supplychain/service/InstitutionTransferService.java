package com.hospital.spd.supplychain.service;

import com.hospital.spd.common.OperatorContextProvider;
import com.hospital.spd.common.QuantityRules;
import com.hospital.spd.common.service.AuditLogService;
import com.hospital.spd.common.service.DocumentKind;
import com.hospital.spd.common.service.DocumentNumberService;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.*;

@Service
@Transactional
public class InstitutionTransferService {
    private final JdbcTemplate db;
    private final OperatorContextProvider users;
    private final AuditLogService audit;
    private final InventoryMovementService movements;
    public InstitutionTransferService(JdbcTemplate db,OperatorContextProvider users,AuditLogService audit,
                                      InventoryMovementService movements) {
        this.db=db;
        this.users=users;
        this.audit=audit;
        this.movements=movements;
    }
    public record Request(long sourceId,long targetId,String productCode,BigDecimal quantity,LocalDate validUntil,
                          List<String> uniqueCodes) {
        public Request(long source,long target,String product,BigDecimal qty,LocalDate until) {
            this(source,target,product,qty,until,List.of());
        }
    }
    public record Terms(String org,String productCode,BigDecimal price,String scope) {}

    public void publish(Terms terms) {
        requireAdmin();
        if (terms.org==null || !terms.org.matches("[A-Z0-9_-]{1,48}") ||
                terms.price==null || terms.price.signum()<=0 || terms.price.scale()>6
                || terms.price.compareTo(BigDecimal.TEN.pow(12))>=0 ||
                !("campus".equals(terms.scope)||"institution".equals(terms.scope)))
            throw new IllegalArgumentException("请核对机构、最小单位正单价（最多六位小数）及结算范围");
        if(db.queryForList("SELECT campus_id FROM campus WHERE institution_code=? AND deleted=0 AND status=1 FOR SHARE",
                Long.class,terms.org).isEmpty()) throw new IllegalArgumentException("机构无有效院区");
        var ids=db.queryForList("SELECT product_id FROM product WHERE product_code=? AND status=1 AND deleted=0 FOR UPDATE",
                Long.class,terms.productCode);
        if(ids.size()!=1) throw new IllegalArgumentException("请核对医院耗材编码");
        db.update("""
                INSERT INTO institution_transfer_terms(institution_code,product_id,unit_price,settlement_scope,operator_id)
                VALUES (?,?,?,?,?)
                """,terms.org,ids.get(0),terms.price,terms.scope,users.current().userId());
        audit.record("institution_transfer","publish_terms",ids.get(0),terms.productCode,
                terms.org+" / "+terms.price.toPlainString()+" / "+terms.scope);
    }

    private long version(String org,long product) {
        var ids=db.queryForList("""
                SELECT terms_id FROM institution_transfer_terms WHERE institution_code=? AND product_id=?
                ORDER BY terms_id DESC LIMIT 1 FOR SHARE
                """,Long.class,org,product);
        if(ids.isEmpty()) throw new IllegalArgumentException("请先维护机构 "+org+" 的调拨单价及结算范围");
        return ids.get(0);
    }

    private record Site(long warehouse,String org,Long manager) {}
    private record Route(Site source,Site target) {}

    private boolean admin() {
        return users.current().roles().stream().anyMatch(r->"admin".equalsIgnoreCase(r)||"ROLE_ADMIN".equalsIgnoreCase(r));
    }
    private void requireAdmin() {
        if (!admin()) throw new AccessDeniedException("需要机构调拨管理权限");
    }
    private static Route lockRoute(JdbcTemplate db,long source,long target) {
        var sites=db.query("""
                SELECT w.warehouse_id,c.institution_code,w.manager_user_id
                  FROM warehouse w JOIN campus c ON c.campus_name=w.campus_name
                 WHERE w.warehouse_id IN (?,?) AND w.status=1 AND w.deleted=0 AND c.status=1 AND c.deleted=0
                 ORDER BY w.warehouse_id FOR SHARE
                """,(rs,n)->new Site(rs.getLong(1),rs.getString(2),rs.getObject(3,Long.class)),source,target);
        if (sites.size()!=2) throw new IllegalArgumentException("调拨仓库或院区无效");
        return sites.get(0).warehouse()==source ? new Route(sites.get(0),sites.get(1)):new Route(sites.get(1),sites.get(0));
    }

    // Flows that post separate debit and credit events cannot execute an institution transfer.
    static void requireInternal(JdbcTemplate db,long source,long target) {
        var invalid=db.queryForList("""
                SELECT 1 FROM (SELECT ? source_id, ? target_id) route
                  LEFT JOIN warehouse src ON src.warehouse_id=route.source_id
                  LEFT JOIN warehouse dst ON dst.warehouse_id=route.target_id
                  LEFT JOIN campus a ON a.campus_name=src.campus_name AND a.status=1 AND a.deleted=0
                  LEFT JOIN campus b ON b.campus_name=dst.campus_name AND b.status=1 AND b.deleted=0
                 WHERE COALESCE(a.institution_code,'HOSPITAL')<>COALESCE(b.institution_code,'HOSPITAL')
                 FOR SHARE
                """,Integer.class,source,target);
        if (!invalid.isEmpty()) throw new IllegalArgumentException("跨机构操作，请核对机构归属");
    }

    // Consume exactly one authorization inside the stock transaction. A failed deduction rolls it back.
    static void checkMovement(JdbcTemplate db,long source,long target,long product,BigDecimal qty,String type,Long id) {
        var route=lockRoute(db,source,target);
        boolean ticket="institution_transfer".equals(type);
        if (route.source.org.equals(route.target.org) && !ticket) return;
        if (!ticket || id==null) throw new IllegalArgumentException("跨机构调拨需有效授权、审批及双方确认");
        consumeAuthorization(db,route,product,qty,id,false);
    }

    private static void consumeAuthorization(JdbcTemplate db,Route route,long product,BigDecimal qty,long id,boolean high) {
        if (db.update("""
                UPDATE institution_transfer SET executed_at=NOW()
                 WHERE transfer_id=? AND source_id=? AND target_id=? AND product_id=? AND quantity=?
                   AND source_terms_id IS NOT NULL AND target_terms_id IS NOT NULL
                   AND high_value=? AND source_org=? AND target_org=? AND source_manager=? AND target_manager=?
                   AND approved_by IS NOT NULL AND source_confirmed_by=source_manager AND target_confirmed_by=target_manager
                   AND executed_at IS NULL AND cancelled_at IS NULL AND valid_until>=CURRENT_DATE
                """,id,route.source.warehouse,route.target.warehouse,product,qty,high,
                route.source.org,route.target.org,route.source.manager,route.target.manager)!=1)
            throw new IllegalArgumentException("跨机构调拨需有效授权、审批及双方确认");
    }

    public Map<String,Object> options() {
        var result=new LinkedHashMap<String,Object>();
        result.put("admin",admin());
        result.put("userId",users.current().userId());
        if (admin()) {
            result.put("terms",db.queryForList("""
                    SELECT v.institution_code org,p.product_code productCode,v.unit_price price,v.settlement_scope scope
                      FROM institution_transfer_terms v JOIN product p ON p.product_id=v.product_id
                      JOIN (SELECT MAX(terms_id) terms_id FROM institution_transfer_terms
                              GROUP BY institution_code,product_id) latest ON latest.terms_id=v.terms_id
                     ORDER BY v.terms_id DESC
                    """));
            result.put("campuses",db.queryForList("""
                    SELECT campus_id id,campus_name name,institution_code org FROM campus WHERE deleted=0 AND status=1
                    """));
            result.put("warehouses",db.queryForList("""
                    SELECT w.warehouse_id id,w.warehouse_name name,c.campus_name campus,c.institution_code org
                      FROM warehouse w JOIN campus c ON c.campus_name=w.campus_name
                     WHERE w.deleted=0 AND w.status=1 AND c.deleted=0 AND c.status=1 AND w.manager_user_id IS NOT NULL
                    """));
        }
        var rows=db.queryForList("""
                SELECT t.transfer_id id,s.warehouse_name sourceName,d.warehouse_name targetName,
                       t.source_org sourceOrg,t.target_org targetOrg,p.product_code productCode,p.product_name productName,
                       a.unit_price sourcePrice,a.settlement_scope sourceScope,ROUND(a.unit_price*t.quantity,2) sourceAmount,
                       b.unit_price targetPrice,b.settlement_scope targetScope,ROUND(b.unit_price*t.quantity,2) targetAmount,
                       t.quantity,t.valid_until validUntil,t.source_manager sourceManager,t.target_manager targetManager,
                       t.authorized_by author,t.approved_by approver,t.source_confirmed_by sent,t.target_confirmed_by accepted,
                       t.executed_at executed,t.cancelled_at cancelled,t.valid_until<CURRENT_DATE expired
                  FROM institution_transfer t JOIN warehouse s ON s.warehouse_id=t.source_id
                  JOIN warehouse d ON d.warehouse_id=t.target_id JOIN product p ON p.product_id=t.product_id
                  LEFT JOIN institution_transfer_terms a ON a.terms_id=t.source_terms_id AND (? OR t.source_manager=?)
                  LEFT JOIN institution_transfer_terms b ON b.terms_id=t.target_terms_id AND (? OR t.target_manager=?)
                 WHERE ? OR (t.source_manager=? AND s.manager_user_id=?) OR (t.target_manager=? AND d.manager_user_id=?)
                 ORDER BY (t.executed_at IS NULL AND t.cancelled_at IS NULL AND t.valid_until>=CURRENT_DATE) DESC,t.transfer_id DESC
                """,admin(),users.current().userId(),admin(),users.current().userId(),admin(),users.current().userId(),users.current().userId(),users.current().userId(),users.current().userId());
        if (!rows.isEmpty()) {
            var codes=new HashMap<Long,List<String>>();
            String keys=String.join(",", Collections.nCopies(rows.size(),"?"));
            for (var unit : db.queryForList("SELECT transfer_id,unique_code FROM institution_transfer_trace WHERE transfer_id IN ("+
                    keys+") ORDER BY trace_code_id",rows.stream().map(row->row.get("id")).toArray())) {
                codes.computeIfAbsent(number(unit,"transfer_id"),k->new ArrayList<>()).add((String)unit.get("unique_code"));
            }
            rows.forEach(row->row.put("uniqueCodes",codes.getOrDefault(number(row,"id"),List.of())));
        }
        result.put("settlements",db.queryForList("""
                SELECT v.institution_code org,l.direction,v.settlement_scope scope,
                       IF(v.settlement_scope='campus',l.campus_name,NULL) campus,
                       COUNT(*) lineCount,SUM(l.amount) amount
                  FROM institution_transfer_settlement l
                  JOIN institution_transfer_terms v USING(terms_id)
                  JOIN warehouse w ON w.warehouse_id=l.warehouse_id
                 WHERE ? OR (l.manager_id=? AND w.manager_user_id=? AND w.status=1 AND w.deleted=0)
                 GROUP BY v.institution_code,l.direction,v.settlement_scope,
                          IF(v.settlement_scope='campus',l.campus_name,NULL)
                 ORDER BY org,l.direction,campus
                """,admin(),users.current().userId(),users.current().userId()));
        result.put("rows",rows);
        return result;
    }

    public void assign(long campus,String code) {
        requireAdmin();
        if (code==null || !code.matches("[A-Z0-9_-]{1,48}")) throw new IllegalArgumentException("机构编码仅支持大写字母、数字、下划线和短横线");
        if (db.update("UPDATE campus SET institution_code=? WHERE campus_id=? AND deleted=0 AND status=1",code,campus)!=1)
            throw new IllegalArgumentException("院区无效");
        audit.record("campus","assign_institution",campus,String.valueOf(campus),code);
    }

    public long authorize(Request request) {
        requireAdmin();
        var route=lockRoute(db,request.sourceId,request.targetId);
        if (route.source.org.equals(route.target.org)) throw new IllegalArgumentException("同机构请使用普通调拨");
        if (route.source.manager==null || route.target.manager==null || route.source.manager.equals(route.target.manager))
            throw new IllegalArgumentException("请指定不同的调出和调入仓库负责人");
        if (request.validUntil==null || request.validUntil.isBefore(LocalDate.now())) throw new IllegalArgumentException("授权已过期");
        var codes=new TreeSet<String>();
        if (request.uniqueCodes!=null) for (String code:request.uniqueCodes) {
            if (code==null || code.isBlank() || code.length()>120 || !codes.add(code.trim()))
                throw new IllegalArgumentException("唯一码为空、过长或重复");
        }
        boolean high=!codes.isEmpty();
        var quantity=QuantityRules.positive(request.quantity,"调拨数量");
        if (high && quantity.compareTo(BigDecimal.valueOf(codes.size()))!=0)
            throw new IllegalArgumentException("唯一码数量与调拨数量不一致");
        var products=db.queryForList("""
                SELECT product_id FROM product WHERE product_code=? AND status=1 AND deleted=0 AND is_high_value=? FOR SHARE
                """,Long.class,request.productCode,high);
        if (products.size()!=1) throw new IllegalArgumentException("请核对耗材编码，高值须逐件扫码，散货无需唯一码");
        db.update("""
                INSERT INTO institution_transfer(source_id,target_id,source_org,target_org,source_manager,target_manager,
                    product_id,quantity,authorized_by,valid_until,high_value,source_terms_id,target_terms_id) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?)
                """,request.sourceId,request.targetId,route.source.org,route.target.org,route.source.manager,route.target.manager,
                products.get(0),quantity,users.current().userId(),request.validUntil,high,
                version(route.source.org,products.get(0)),version(route.target.org,products.get(0)));
        long id=db.queryForObject("SELECT LAST_INSERT_ID()",Long.class);
        for (String code:codes) {
            var unit=lockUnit(code,products.get(0),request.sourceId);
            if (!db.queryForList("""
                    SELECT t.transfer_id FROM institution_transfer_trace x JOIN institution_transfer t USING(transfer_id)
                     WHERE x.trace_code_id=? AND t.cancelled_at IS NULL AND t.executed_at IS NULL
                       AND t.valid_until>=CURRENT_DATE FOR UPDATE
                    """,Long.class,unit.trace).isEmpty()) throw new IllegalArgumentException("唯一码已有有效调拨授权");
            db.update("INSERT INTO institution_transfer_trace(transfer_id,trace_code_id,batch_id,unique_code) VALUES (?,?,?,?)",
                    id,unit.trace,unit.batch,code);
        }
        audit.record("institution_transfer","authorize",id,String.valueOf(id),request.productCode);
        return id;
    }

    public void act(long id,String action) {
        long user=users.current().userId();
        var rows=db.queryForList("""
                SELECT * FROM institution_transfer WHERE transfer_id=? AND executed_at IS NULL
                 AND cancelled_at IS NULL AND valid_until>=CURRENT_DATE FOR UPDATE
                """,id);
        if (rows.isEmpty()) throw new IllegalArgumentException("调拨授权不存在、已处理或过期");
        var row=rows.get(0);
        if ("cancel".equals(action)) {
            requireAdmin();
            db.update("UPDATE institution_transfer SET cancelled_at=NOW() WHERE transfer_id=?",id);
        } else {
            long source=number(row,"source_id"),target=number(row,"target_id");
            var route=lockRoute(db,source,target);
            if (!route.source.org.equals(row.get("source_org")) || !route.target.org.equals(row.get("target_org"))
                    || !Objects.equals(route.source.manager,number(row,"source_manager"))
                    || !Objects.equals(route.target.manager,number(row,"target_manager")))
                throw new IllegalArgumentException("机构或仓库负责人已变更，请重新授权");
            long item=number(row,"product_id");
            if (row.get("source_terms_id")==null || row.get("target_terms_id")==null
                    || version(route.source.org,item)!=number(row,"source_terms_id")
                    || version(route.target.org,item)!=number(row,"target_terms_id"))
                throw new IllegalArgumentException("机构调拨单价或结算配置缺失或已变更，请撤销后重新授权");
            if ("approve".equals(action)) {
                requireAdmin();
                if (number(row,"authorized_by")==user || row.get("approved_by")!=null)
                    throw new IllegalArgumentException("须由另一名管理员审批且不可重复审批");
                db.update("UPDATE institution_transfer SET approved_by=? WHERE transfer_id=?",user,id);
            } else {
                if (row.get("approved_by")==null) throw new IllegalArgumentException("请先审批");
                boolean sending="send".equals(action);
                if (!(sending || "receive".equals(action)) || user!=(sending?route.source.manager:route.target.manager))
                    throw new AccessDeniedException("仅对应仓库负责人可确认");
                String column=sending?"source_confirmed_by":"target_confirmed_by";
                if (row.get(column)!=null) throw new IllegalArgumentException("请勿重复确认");
                db.update("UPDATE institution_transfer SET "+column+"=? WHERE transfer_id=?",user,id);
                if (row.get(sending?"target_confirmed_by":"source_confirmed_by")!=null) {
                    long product=number(row,"product_id");
                    boolean high=Boolean.TRUE.equals(row.get("high_value")) || row.get("high_value") instanceof Number n && n.intValue()==1;
                    if (db.queryForList("SELECT product_id FROM product WHERE product_id=? AND is_high_value=? AND status=1 AND deleted=0 FOR SHARE",Long.class,product,high).isEmpty())
                        throw new IllegalArgumentException("耗材状态已变更");
                    if (high) moveUnits(id,route,product,(BigDecimal)row.get("quantity"));
                    else movements.transferAvailableFifo(source,target,product,(BigDecimal)row.get("quantity"),
                            "institution_transfer",id,"跨机构调拨");
                    for(String direction:List.of("out","in")) {
                        boolean out=direction.equals("out");
                        if(db.update("""
                                INSERT INTO institution_transfer_settlement
                                  (transfer_id,direction,terms_id,warehouse_id,campus_name,manager_id,amount)
                                SELECT t.transfer_id,?,v.terms_id,w.warehouse_id,w.campus_name,w.manager_user_id,
                                       ROUND(v.unit_price*t.quantity,2)
                                  FROM institution_transfer t JOIN institution_transfer_terms v ON v.terms_id=?
                                  JOIN warehouse w ON w.warehouse_id=?
                                 WHERE t.transfer_id=? AND t.executed_at IS NOT NULL AND v.product_id=t.product_id
                                """,direction,row.get(out?"source_terms_id":"target_terms_id"),out?source:target,id)!=1)
                            throw new IllegalArgumentException("双方结算明细生成失败，调拨已回滚");
                    }
                }
            }
        }
        audit.record("institution_transfer",action,id,String.valueOf(id),"跨机构调拨");
    }
    private record Unit(long trace,long batch) {}
    private Unit lockUnit(String code,long product,long source) {
        var matches=db.query("""
                SELECT t.trace_code_id,t.batch_id FROM udi_trace_code u
                  JOIN inventory_batch_trace_code t ON t.trace_code_id=u.trace_code_id
                  JOIN inventory_batch b ON b.batch_id=t.batch_id
                 WHERE u.unique_code=? AND BINARY u.unique_code=BINARY ? AND u.trace_scope='high_value'
                   AND t.current_warehouse_id=? AND b.product_id=? AND b.status=1
                   AND (b.expire_date IS NULL OR b.expire_date>=CURRENT_DATE)
                   AND (u.expire_date IS NULL OR u.expire_date>=CURRENT_DATE)
                   AND t.lifecycle_status IN ('in_stock','signed') AND u.current_status=t.lifecycle_status
                   AND u.risk_level='normal' AND NULLIF(u.patient_no,'') IS NULL
                   AND NOT EXISTS (SELECT 1 FROM udi_trace_patient_binding pb WHERE pb.trace_code_id=t.trace_code_id AND pb.binding_status='bound')
                   AND NOT EXISTS (SELECT 1 FROM settlement_bill_item si WHERE si.trace_code_id=t.trace_code_id)
                 FOR UPDATE
                """,(rs,n)->new Unit(rs.getLong(1),rs.getLong(2)),code,code,source,product);
        if (matches.size()!=1) throw new IllegalArgumentException("唯一码不可调拨，请核对来源仓库、批次、效期和使用状态");
        return matches.get(0);
    }

    private void moveUnits(long id,Route route,long product,BigDecimal qty) {
        var units=db.queryForList("SELECT * FROM institution_transfer_trace WHERE transfer_id=? ORDER BY unique_code FOR UPDATE",id);
        if (units.size()!=qty.intValueExact()) throw new IllegalArgumentException("高值调拨明细与核准数量不符");
        consumeAuthorization(db,route,product,qty,id,true);
        for (var row:units) {
            Unit unit=lockUnit((String)row.get("unique_code"),product,route.source.warehouse);
            if (unit.trace!=number(row,"trace_code_id") || unit.batch!=number(row,"batch_id"))
                throw new IllegalArgumentException("授权后唯一码关联已变更");
            moveUnit(id,route,product,unit,"institution_transfer","跨机构调拨");
        }
    }

    long transferPeerUnit(long id,long source,long target,long product,String code) {
        var route=lockRoute(db,source,target);
        if (!route.source.org.equals(route.target.org)) throw new IllegalArgumentException("仅支持同一机构");
        var unit=lockUnit(code,product,source);
        if (!db.queryForList("""
                SELECT t.transfer_id FROM institution_transfer_trace x JOIN institution_transfer t USING(transfer_id)
                 WHERE x.trace_code_id=? AND t.cancelled_at IS NULL AND t.executed_at IS NULL
                   AND t.valid_until>=CURRENT_DATE FOR UPDATE
                """,Long.class,unit.trace).isEmpty()) throw new IllegalArgumentException("唯一码已有有效调拨授权");
        moveUnit(id,route,product,unit,"peer_transfer","同级科室调拨");
        return unit.trace;
    }

    private void moveUnit(long id,Route route,long product,Unit unit,String type,String title) {
        long target=route.target.warehouse;
        var destination=db.queryForMap("""
                SELECT w.warehouse_name,d.dept_name,
                       IF(w.warehouse_type='central' OR w.warehouse_type LIKE '%中心%' OR w.warehouse_type LIKE '%一级%','in_stock','signed') lifecycle
                  FROM warehouse w LEFT JOIN sys_dept d ON d.dept_id=w.dept_id WHERE w.warehouse_id=?
                """,target);
        var numbers=new DocumentNumberService(db);
        long out=movements.consumeSpecificBatchEvent(route.source.warehouse,product,unit.batch,BigDecimal.ONE,
                "warehouse_transfer_out",type,id,title+"调出").eventId();
        long in=movements.receiveAvailable(target,product,unit.batch,BigDecimal.ONE,
                "warehouse_transfer_in",type,id,title+"调入");
        db.update("""
                INSERT INTO inventory_event_trace_code(event_id,trace_code_id,trace_type,linked_quantity)
                VALUES (?,?,'high_value_unit',1),(?,?,'high_value_unit',1)
                """,out,unit.trace,in,unit.trace);
        db.update("UPDATE inventory_batch_trace_code SET current_warehouse_id=?,lifecycle_status=? WHERE trace_code_id=?",
                target,destination.get("lifecycle"),unit.trace);
        db.update("""
                UPDATE udi_trace_code SET current_status=?,current_location=?,current_department=?,responsible_person=?,
                    last_event_name=?,last_event_time=NOW() WHERE trace_code_id=?
                """,destination.get("lifecycle"),destination.get("warehouse_name"),destination.get("dept_name"),
                users.current().username(),title,unit.trace);
        db.update("""
                INSERT INTO udi_trace_event(trace_code_id,event_no,event_type,event_name,biz_no,location_name,
                    department_name,operator_name,event_time,status,sort_order)
                VALUES (?,?,?,?,?,?,?,?,NOW(),'done',50)
                """,unit.trace,numbers.next(DocumentKind.UDI_TRACE_EVENT),type,title,("peer_transfer".equals(type)?"PT-":"IT-")+id,destination.get("warehouse_name"),
                destination.get("dept_name"),users.current().username());
    }
    private static long number(Map<String,Object> row,String field) { return ((Number)row.get(field)).longValue(); }
}
