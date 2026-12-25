package com.hospital.spd.supplychain.service;

import com.hospital.spd.supplychain.SupplyChainSupport;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.util.*;

@Service
public class DeliveryHandoffService {
    private final JdbcTemplate db;
    private final SupplyChainSupport stock;
    private final DepartmentRequisitionAccessService access;
    public DeliveryHandoffService(JdbcTemplate db,SupplyChainSupport stock,DepartmentRequisitionAccessService access) {
        this.db=db; this.stock=stock; this.access=access;
    }
    public record Change(String action,String mode,String route,String box,String username,String reason) {}
    public Map<String,Object> read(String no) {
        var row=load(db,no,false);
        access.requireDepartment(number(row,"dept"));
        if (row.get("box")!=null) row.put("box","已登记");
        row.put("canConfigure",access.isUnrestricted());
        return row;
    }
    static long number(Map<String,Object> row,String key) { return ((Number)row.get(key)).longValue(); }
    static Map<String,Object> load(JdbcTemplate db,String no,boolean lock) {
        return db.queryForMap("""
            SELECT d.delivery_id id,d.status,r.warehouse_id warehouse,r.dept_id dept,
                   COALESCE(d.receipt_mode,p.mode,'single') mode,d.handoff_box box,d.handoff_route route,
                   d.handoff_by sender,d.actual_signer signer,d.proxy_id proxyId,d.grant_until grantUntil,
                   d.refusal_reason refusalReason,d.refusal_action refusalAction,d.verified_at verifiedAt,
                   d.grant_until>NOW() validGrant,u.username proxyName
              FROM spd_delivery_order d JOIN department_requisition r ON r.requisition_no=d.requisition_no
              LEFT JOIN delivery_sign_policy p ON p.warehouse_id=r.warehouse_id
              LEFT JOIN sys_user u ON u.user_id=d.proxy_id AND u.deleted=0 AND u.status=1
             WHERE d.delivery_no=?
            """+(lock?" FOR UPDATE":""),no);
    }
    @Transactional
    public Map<String,Object> save(String no,Change c) {
        var row=load(db,no,true);
        access.requireDepartment(number(row,"dept"));
        if (!"picked".equals(row.get("status"))) throw new IllegalArgumentException("仅待签收单可操作");
        long actor=stock.operatorId();
        switch (c.action()) {
            case "policy" -> {
                if (!access.isUnrestricted()) throw new IllegalArgumentException("仅全院管理人员可配置");
                access.requirePermission("system-config:write");
                if (!List.of("single","dual","electronic").contains(c.mode())) throw new IllegalArgumentException("无效模式");
                db.update("INSERT INTO delivery_sign_policy VALUES (?,?) ON DUPLICATE KEY UPDATE mode=VALUES(mode)",row.get("warehouse"),c.mode());
            }
            case "send" -> {
                if (row.get("sender")!=null) throw new IllegalArgumentException("已完成交接登记");
                var labels=db.queryForList("""
                        SELECT label_id FROM spd_delivery_package_binding
                         WHERE delivery_id=? AND recalled=0 AND returned=0
                         ORDER BY label_id FOR UPDATE
                        """,Long.class,number(row,"id"));
                for (long labelId : labels) QuotaPackageSources.requireSingleLot(db,labelId);
                db.update("UPDATE spd_delivery_order SET handoff_route=?,handoff_box=?,handoff_by=? WHERE delivery_no=?",
                        required(c.route(),100),required(c.box(),100),actor,no);
            }
            case "grant" -> {
                access.requirePermission("department-requisition:approve");
                var ids=db.queryForList("SELECT user_id FROM sys_user WHERE username=? AND status=1 AND deleted=0 AND user_id<>? AND (dept_id=? OR ?)",
                        Long.class,required(c.username(),50),actor,row.get("dept"),access.isUnrestricted());
                if (ids.size()!=1) throw new IllegalArgumentException("请选择有权限的其他启用用户");
                db.update("""
                    UPDATE spd_delivery_order SET proxy_id=?,grant_by=?,grant_reason=?,grant_until=NOW()+INTERVAL 1 DAY
                     WHERE delivery_no=?
                    """,ids.get(0),actor,required(c.reason(),200),no);
            }
            case "revoke" -> {
                access.requirePermission("department-requisition:approve");
                db.update("UPDATE spd_delivery_order SET grant_until=NOW(),proxy_id=NULL WHERE delivery_no=?",no);
            }
            default -> throw new IllegalArgumentException("未知交接动作");
        }
        stock.writeAudit("delivery",c.action(),number(row,"id"),no,"配送交接 "+Objects.toString(c.reason(),""));
        return read(no);
    }
    static String required(Object raw,int max) {
        String value=Objects.toString(raw,"").trim();
        if (value.isEmpty() || value.length()>max) throw new IllegalArgumentException("请核对交接必填资料或长度");
        return value;
    }
    record Receipt(String no, Long actor, String mode, String signature) {
        void save(JdbcTemplate db) {
            db.update("UPDATE spd_delivery_order SET actual_signer=?,receipt_mode=?,signature_text=? WHERE delivery_no=?",actor,mode,signature,no);
        }
    }
    static Receipt validateReceipt(JdbcTemplate db,String no,Long actor,Map<String,Object> body) {
        var row=load(db,no,true);
        String mode=(String)row.get("mode");
        if ("dual".equals(mode) && (row.get("sender")==null || number(row,"sender")==actor))
            throw new IllegalArgumentException("双人交接须由另一名用户登记配送后再签收");
        if (row.get("box")!=null && !row.get("box").equals(required(body.get("boxCode"),100)))
            throw new IllegalArgumentException("配送箱码不匹配");
        if (row.get("proxyId")!=null && (number(row,"proxyId")!=actor || row.get("proxyName")==null
                || !Set.of("1","true").contains(String.valueOf(row.get("validGrant")))))
            throw new IllegalArgumentException("请由有效授权代签人处理，或先撤销授权");
        String signature=null;
        if ("electronic".equals(mode)) {
            signature=required(body.get("signature"),50);
            if (db.queryForList("SELECT user_id FROM sys_user WHERE user_id=? AND BINARY username=? AND status=1 AND deleted=0",actor,signature).isEmpty())
                throw new IllegalArgumentException("电子签名须输入当前登录账号");
        }
        return new Receipt(no,actor,mode,signature);
    }
}
