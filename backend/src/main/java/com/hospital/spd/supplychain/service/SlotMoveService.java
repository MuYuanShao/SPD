package com.hospital.spd.supplychain.service;

import com.hospital.spd.common.OperatorContextProvider;
import com.hospital.spd.common.service.InventoryEventCommand;
import com.hospital.spd.common.service.InventoryEventService;
import com.hospital.spd.supplychain.SupplyChainSupport;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.math.BigDecimal;
import java.util.*;

@Service
public class SlotMoveService {
    public record Move(long warehouse, String batch, String source, String destination, int quantity, String reference) {}
    private final JdbcTemplate db;
    private final InventoryEventService events;
    private final OperatorContextProvider operators;
    private final SupplyChainSupport support;

    public SlotMoveService(JdbcTemplate db, InventoryEventService events, OperatorContextProvider operators,
                           SupplyChainSupport support) {
        this.db=db;
        this.events=events;
        this.operators=operators;
        this.support=support;
    }

    private long actor() {
        var user=operators.current();
        if (!user.canViewAllData() || user.userId()==null) throw new AccessDeniedException("需全院数据权限");
        return user.userId();
    }

    private static final String NORMAL = """
             AND l.status=1 AND l.deleted=0 AND (l.product_id IS NULL OR l.product_id=b.product_id)
             AND l.location_type NOT REGEXP '待验|待检|隔离|不合格|quarantine|pending|reject|待上架|staging'
            """;

    @Transactional(readOnly=true)
    public String recommend(long warehouse, long batch, int quantity) {
        actor();
        if (quantity<1) throw new IllegalArgumentException("请填写正整数数量");
        var slots=db.queryForList("""
                SELECT l.location_code FROM warehouse_location l
                JOIN warehouse_putaway t ON t.warehouse_id=l.warehouse_id
                JOIN inventory_batch b ON b.batch_id=t.batch_id
                JOIN product p ON p.product_id=b.product_id AND p.is_high_value=0
                JOIN warehouse w ON w.warehouse_id=l.warehouse_id
                WHERE l.warehouse_id=? AND t.batch_id=? AND t.completed_at IS NULL AND t.freeze_event_id IS NULL
                """ + " AND " + ProcurementControlService.CENTRAL + NORMAL + """
                  AND (COALESCE(l.capacity_limit,0)<=0 OR l.capacity_limit>=?+COALESCE((
                       SELECT SUM(available_qty+locked_qty+isolated_qty+in_transit_qty)
                       FROM inventory_balance i WHERE i.location_id=l.location_id),0))
                ORDER BY l.product_id IS NULL,l.location_code LIMIT 1
                """,String.class,warehouse,batch,quantity);
        if(slots.isEmpty()) throw new IllegalArgumentException("无可用合格货位，请核对容量或分批上架");
        return slots.get(0);
    }

    @Transactional
    public long move(Move m) {
        long user=actor();
        if(m.quantity()<1 || m.reference()==null || m.reference().isBlank() || m.reference().length()>80
                || m.source()==null || m.destination()==null || m.source().isBlank() || m.destination().isBlank())
            throw new IllegalArgumentException("请核对货位、数量与移位流水号");
        var rows=db.queryForList("""
                SELECT l.location_id,l.capacity_limit,l.location_code=? AS origin,b.product_id,b.batch_id
                FROM warehouse_location l JOIN warehouse w ON w.warehouse_id=l.warehouse_id
                JOIN inventory_batch b ON b.system_batch_no=?
                JOIN product p ON p.product_id=b.product_id AND p.is_high_value=0
                WHERE l.warehouse_id=? AND l.location_code IN (?,?)
                  AND (b.expire_date IS NULL OR b.expire_date>=CURRENT_DATE)
                """ + " AND " + ProcurementControlService.CENTRAL + NORMAL +" ORDER BY l.location_id FOR UPDATE",m.source(),m.batch(),m.warehouse(),m.source(),m.destination());
        if(rows.size()!=2 || !rows.get(0).get("batch_id").equals(rows.get(1).get("batch_id"))) throw new IllegalArgumentException("请扫描同库不同合格货位并核对低值批次");
        int index=Boolean.TRUE.equals(rows.get(0).get("origin")) || "1".equals(String.valueOf(rows.get(0).get("origin")))?0:1;
        var from=rows.get(index);
        var to=rows.get(1-index);
        long source=((Number)from.get("location_id")).longValue();
        long dest=((Number)to.get("location_id")).longValue();
        long batch=((Number)from.get("batch_id")).longValue();
        long product=((Number)from.get("product_id")).longValue();
        var qty=BigDecimal.valueOf(m.quantity());
        if(to.get("capacity_limit") instanceof Number cap && cap.doubleValue()>0) {
            var used=db.queryForList("""
                    SELECT available_qty+locked_qty+isolated_qty+in_transit_qty FROM inventory_balance
                    WHERE location_id=? FOR UPDATE
                    """,BigDecimal.class,dest).stream().reduce(BigDecimal.ZERO,BigDecimal::add);
            if(used.add(qty).compareTo(new BigDecimal(cap.toString()))>0) throw new IllegalArgumentException("目标货位容量不足");
        }
        if(!db.queryForList("SELECT move_id FROM warehouse_slot_move WHERE request_no=? FOR UPDATE",m.reference().strip()).isEmpty())
            throw new IllegalArgumentException("移位流水已处理");
        db.update("""
                INSERT INTO warehouse_slot_move(request_no,warehouse_id,batch_id,from_location,to_location,quantity,operator_id)
                VALUES(?,?,?,?,?,?,?)
                """,m.reference().strip(),m.warehouse(),batch,source,dest,qty,user);
        long id=db.queryForObject("SELECT LAST_INSERT_ID()",Long.class);
        if(db.update("""
                UPDATE inventory_balance SET available_qty=available_qty-?
                WHERE warehouse_id=? AND product_id=? AND batch_id=? AND location_id=? AND available_qty>=?
                """,qty,m.warehouse(),product,batch,source,qty)!=1) throw new IllegalArgumentException("原货位可用量不足");
        db.update("""
                INSERT INTO inventory_balance(warehouse_id,product_id,batch_id,location_id,available_qty)
                VALUES(?,?,?,?,?) ON DUPLICATE KEY UPDATE available_qty=available_qty+?
                """,m.warehouse(),product,batch,dest,qty,qty);
        // Locked units retain priority over available units for settled stock.
        var paid=db.queryForObject("""
                SELECT GREATEST(0,COALESCE((SELECT SUM(qty) FROM loose_settled_delta d
                   WHERE d.warehouse_id=i.warehouse_id AND d.batch_id=i.batch_id
                     AND d.location_id=i.location_id),0)-i.locked_qty)
                  FROM inventory_balance i WHERE i.warehouse_id=? AND i.batch_id=? AND i.location_id=?
                """,BigDecimal.class,m.warehouse(),batch,source).min(qty);
        long outbound=0;
        for(long slot:new long[]{source,dest}) {
            var after=db.queryForObject("""
                    SELECT available_qty FROM inventory_balance WHERE warehouse_id=? AND batch_id=? AND location_id=?
                    """,BigDecimal.class,m.warehouse(),batch,slot);
            long event=events.record(new InventoryEventCommand(slot==source?"slot_move_out":"slot_move_in",
                    "warehouse_slot_move",id,m.warehouse(),product,batch,slot==source?qty.negate():qty,
                    after,"扫码移位 "+m.reference(),List.of(),slot,null));
            if(slot==source) outbound=event;
            else if(paid.signum()>0) db.update("""
                    INSERT INTO loose_settled_issue(event_id,settled_qty,transfer_in_event_id) VALUES(?,?,?)
                    """,outbound,paid,event);
            db.update("UPDATE inventory_balance SET last_event_id=? WHERE warehouse_id=? AND batch_id=? AND location_id=?",
                    event,m.warehouse(),batch,slot);
        }
        support.writeAudit("procurement_control","slot_move",id,m.reference(),"扫码移位 "+source+" → "+dest+" 数量 "+qty);
        return id;
    }
}
