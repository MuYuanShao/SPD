package com.hospital.spd.supplychain.service;

import com.hospital.spd.common.OperatorContext;
import com.hospital.spd.common.service.AuditLogService;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.*;
import static org.assertj.core.api.Assertions.*;

@SpringBootTest
@EnabledIfEnvironmentVariable(named="SPD_MYSQL_INTEGRATION_TESTS",matches="true")
class PeerStockMysqlTest {
    static IsolatedMysqlDatabase database;
    @DynamicPropertySource static void register(DynamicPropertyRegistry registry) {
        database=new IsolatedMysqlDatabase();
        database.register(registry);
    }
    @AfterAll static void close() { if (database!=null) database.close(); }
    @Autowired JdbcTemplate db;
    @Autowired InventoryMovementService movement;
    @Autowired PlatformTransactionManager manager;
    TransactionTemplate tx;
    InstitutionTransferService service;
    @Autowired SettlementPointService settlements;
    @Autowired com.hospital.spd.specialty.service.QuotaPackageTraceFlowService packs;
    PeerStockService peer;
    long dept;
    long user,source,target,product,batch,campus;
    String code;

    long insert(String sql,Object... args) {
        db.update(sql,args);
        return db.queryForObject("SELECT LAST_INSERT_ID()",Long.class);
    }
    OperatorContext operator() {
        return new OperatorContext(user,"test","127.0.0.1",List.of(user<3?"ROLE_ADMIN":"operator"),null,1);
    }
    @BeforeEach void fixture() {
        assertThat(db.queryForObject("SELECT DATABASE()",String.class)).matches("spd_test_[0-9a-f]{32}");
        tx=new TransactionTemplate(manager);
        service=new InstitutionTransferService(db,this::operator,new AuditLogService(db,this::operator),movement);
        peer=new PeerStockService(db,new DepartmentRequisitionAccessService(db,this::operator),this::operator,
                new AuditLogService(db,this::operator),movement,service,packs);
        user=1;
        code=UUID.randomUUID().toString().replace("-","");
        tx.executeWithoutResult(status->{
            insert("INSERT INTO campus(campus_code,campus_name) VALUES (?,?)",code,code);
            campus=insert("INSERT INTO campus(campus_code,campus_name) VALUES (?,?)",code+"B",code+"B");
            String wh="INSERT INTO warehouse(warehouse_code,warehouse_name,warehouse_type,campus_name,manager_user_id) VALUES (?,?,'二级库',?,?)";
            source=insert(wh,code,code,code,3);
            target=insert(wh,code+"B",code+"B",code+"B",4);
            long first=insert("INSERT INTO sys_dept(dept_code,dept_name,campus_name) VALUES (?,?,?)",code,code,code);
            dept=insert("INSERT INTO sys_dept(dept_code,dept_name,campus_name) VALUES (?,?,?)",code+"B",code+"B",code+"B");
            db.update("UPDATE warehouse SET dept_id=? WHERE warehouse_id=?",first,source);
            db.update("UPDATE warehouse SET dept_id=? WHERE warehouse_id=?",dept,target);
            long category=insert("INSERT INTO product_category(category_code,category_name,level) VALUES (?,?,1)",code,code);
            product=insert("INSERT INTO product(product_code,product_name,spec_model,category_id,unit,is_high_value) VALUES (?,?,'测试',?,'件',0)",code,code,category);
            batch=insert("INSERT INTO inventory_batch(system_batch_no,product_id,batch_unit_price) VALUES (?,?,10)",code,product);
            long supplier=insert("""
                    INSERT INTO supplier(supplier_code,supplier_name,credit_code,supplier_type,contact_name,contact_phone)
                    VALUES (?,?,?,'配送商','验收','13000000000')
                    """,code,code,code.substring(3,21));
            db.update("UPDATE inventory_batch SET supplier_id=?,ownership_type='consignment',settlement_mode='department_consumption' WHERE batch_id=?",supplier,batch);
            db.update("INSERT INTO inventory_balance(warehouse_id,product_id,batch_id,available_qty) VALUES (?,?,?,10)",source,product,batch);
        });
    }
    private long receipt(int qty) {
        return tx.execute(status->{
            long event=movement.receiveAvailable(source,product,batch,BigDecimal.valueOf(qty),
                    "delivery_sign_in","spd_delivery_order",batch,"科室签收");
            long bill=insert("""
                    INSERT INTO settlement_bill(settlement_no,supplier_id,settlement_period,settlement_mode,total_amount,status)
                    SELECT ?,supplier_id,'2026-01','department_receipt',?,'confirmed' FROM inventory_batch WHERE batch_id=?
                    """,code,qty*10,batch);
            return insert("""
                    INSERT INTO settlement_bill_item(settlement_id,source_biz_type,source_biz_id,product_id,batch_id,quantity,unit_price,amount,goods_type)
                    VALUES (?,'department_receipt',?,?,?,?,10,?,'loose')
                    """,bill,event,product,batch,qty,qty*10);
        });
    }
    private long value(String sql,Object... args) { return db.queryForObject(sql,Long.class,args); }
    private long quantity(long warehouse) {
        return value("SELECT COALESCE(SUM(available_qty),0) FROM inventory_balance WHERE warehouse_id=? AND product_id=?",warehouse,product);
    }
    private long move(String kind,int quantity) {
        return tx.execute(status->peer.move(new PeerStockService.Transfer(code,kind,source,target,code,BigDecimal.valueOf(quantity),null,null)));
    }
    @Test void mixedLoanSettlesOnlyUnpaidPortionAtActualConsumer() {
        long item=receipt(2);
        long ticket=move("loan",5);
        assertThat(quantity(source)).isEqualTo(7);
        assertThat(quantity(target)).isEqualTo(5);
        assertThat(value("SELECT SUM(qty) FROM loose_settled_delta WHERE warehouse_id=? AND batch_id=?",target,batch)).isEqualTo(2);
        assertThat(value("SELECT COUNT(*) FROM settlement_bill_item WHERE batch_id=?",batch)).isOne();
        assertThat(value("SELECT COUNT(*) FROM inventory_event WHERE source_biz_type='peer_transfer' AND source_biz_id=?",ticket)).isEqualTo(2);
        long use=tx.execute(status->{
            long id=insert("""
                    INSERT INTO department_consumption(consumption_no,dept_id,warehouse_id,consumption_type,status,consume_by)
                    VALUES (?,?,?,'department_consumption','confirmed',1)
                    """,code,dept,target);
            for (var line:movement.consumeAvailableFifo(target,product,BigDecimal.valueOf(5),
                    "department_consumption_out","department_consumption",id,"实际消耗")) {
                db.update("""
                        INSERT INTO department_consumption_item(consumption_id,product_id,batch_id,quantity,unit_price,amount,inventory_issue_event_id)
                        VALUES (?,?,?,?,10,?,?)
                        """,id,product,batch,line.quantity(),line.quantity().multiply(BigDecimal.TEN),line.eventId());
            }
            settlements.generateForConsumption(id);
            return id;
        });
        assertThat(settlements.generateForConsumption(use)).isEmpty();
        assertThat(value("""
                SELECT SUM(i.quantity) FROM settlement_bill_item i JOIN department_consumption_item ci ON ci.item_id=i.source_biz_id
                  JOIN department_consumption dc USING(consumption_id)
                 WHERE i.source_biz_type='department_consumption_item' AND dc.consumption_id=? AND dc.dept_id=?
                """,use,dept)).isEqualTo(3);
        assertThat(value("SELECT amount FROM settlement_bill_item WHERE item_id=?",item)).isEqualTo(20);
    }
    @Test void transferRequiresSameTierAndInstitutionAndRejectsReplay() {
        db.update("UPDATE warehouse SET warehouse_type='三级库' WHERE warehouse_id=?",target);
        assertThatThrownBy(()->move("transfer",1)).hasMessageContaining("同级");
        db.update("UPDATE warehouse SET warehouse_type='二级库' WHERE warehouse_id=?",target);
        db.update("UPDATE campus SET institution_code='SECOND' WHERE campus_id=?",campus);
        assertThatThrownBy(()->move("transfer",1)).hasMessageContaining("跨机构");
        db.update("UPDATE campus SET institution_code='HOSPITAL' WHERE campus_id=?",campus);
        assertThatThrownBy(()->move("transfer",11)).hasMessageContaining("不足");
        move("transfer",1);
        assertThatThrownBy(()->move("transfer",1)).isInstanceOf(org.springframework.dao.DuplicateKeyException.class);
        assertThat(quantity(target)).isOne();
        assertThat(peer.options(false).get("rows")).isNotNull();
    }
    @Test void signedPackageFollowsBorrowingDepartmentAndRetainsTrace() {
        long label=tx.execute(status->{
            long template=insert("INSERT INTO quota_package_template(template_code,template_name,version_no,is_current,status) VALUES (?, ?, 1,1,1)",code,code);
            long id=insert("INSERT INTO quota_package_label(label_no,template_id,warehouse_id,product_id,package_quantity,status) VALUES (?,?,?,?,2,'signed')",code,template,source,product);
            db.update("INSERT INTO quota_package_label_source(label_id,batch_id,source_qty,unit_price,warehouse_id) VALUES (?,?,2,10,?)",id,batch,source);
            packs.ensureTrace(id);
            return id;
        });
        long transfer=tx.execute(status->peer.move(new PeerStockService.Transfer(code,"loan",source,target,code,BigDecimal.valueOf(2),null,code)));
        assertThat(value("SELECT warehouse_id FROM quota_package_label WHERE label_id=? AND status='signed'",label)).isEqualTo(target);
        assertThat(value("""
                SELECT COUNT(*) FROM inventory_event_trace_code link JOIN inventory_event e USING(event_id)
                  JOIN peer_transfer t ON t.trace_code_id=link.trace_code_id AND t.transfer_id=e.source_biz_id
                 WHERE e.source_biz_type='peer_transfer' AND t.transfer_id=?
                """,transfer)).isEqualTo(2);
        assertThat(quantity(target)).isEqualTo(2);
    }
    @Test void exchangeHighUnitRetainsTraceAndSerializesReplacement() {
        long trace=tx.execute(status->{
            db.update("UPDATE product SET is_high_value=1 WHERE product_id=?",product);
            db.update("UPDATE inventory_batch SET settlement_mode='actual_sale' WHERE batch_id=?",batch);
            long id=insert("""
                    INSERT INTO udi_trace_code(udi_code,unique_code,trace_scope,product_code,product_name,current_location,current_status,risk_level,last_event_time)
                    VALUES (?,?,'high_value',?,'验收耗材',?,'signed','normal',NOW())
                    ""","U"+code,code,code,code);
            db.update("INSERT INTO inventory_batch_trace_code(batch_id,trace_code_id,receiving_item_id,current_warehouse_id,lifecycle_status) VALUES (?,?,0,?,'signed')",batch,id,source);
            return id;
        });
        var request=new PeerStockService.Exchange(code,source,code,BigDecimal.ONE,"新批",LocalDate.now().plusMonths(3),code,"R"+code,null);
        long exchange=tx.execute(status->peer.exchange(request));
        assertThat(value("SELECT COUNT(*) FROM free_exchange x JOIN inventory_batch_trace_code t ON t.batch_id=x.replacement_batch_id AND t.trace_code_id=x.trace_code_id WHERE x.exchange_id=? AND x.trace_code_id=? AND x.original_udi=?",exchange,trace,"U"+code)).isOne();
        assertThat(value("SELECT COUNT(*) FROM inventory_event_trace_code WHERE trace_code_id=?",trace)).isEqualTo(2);
        var replacement=db.queryForObject("SELECT b.system_batch_no FROM free_exchange x JOIN inventory_batch b ON b.batch_id=x.replacement_batch_id WHERE x.exchange_id=?",String.class,exchange);
        var reuse=new PeerStockService.Exchange(code+"2",source,replacement,BigDecimal.ONE,"再次换批",LocalDate.now().plusMonths(5),code,"U"+code,null);
        assertThatThrownBy(()->tx.execute(status->peer.exchange(reuse))).hasMessageContaining("已使用");
        assertThat(value("SELECT COUNT(*) FROM free_exchange WHERE trace_code_id=?",trace)).isOne();
        assertThatThrownBy(()->tx.execute(status->peer.exchange(request))).isInstanceOf(IllegalArgumentException.class);
        assertThat(quantity(source)).isEqualTo(10);
    }

    @Test void exchangeWholePackageRejectsPartialAndKeepsSettlementAndLabel() {
        long item=receipt(2);
        long label=tx.execute(status->{
            long template=insert("INSERT INTO quota_package_template(template_code,template_name,version_no,is_current,status) VALUES (?, ?, 1,1,1)",code,code);
            long id=insert("INSERT INTO quota_package_label(label_no,template_id,warehouse_id,product_id,package_quantity,status) VALUES (?,?,?,?,2,'signed')",code,template,source,product);
            db.update("INSERT INTO quota_package_label_source(label_id,batch_id,source_qty,unit_price,warehouse_id) VALUES (?,?,2,10,?)",id,batch,source);
            db.update("UPDATE settlement_bill_item SET trace_code_id=?,goods_type='quota_package' WHERE item_id=?",packs.ensureTrace(id),item);
            return id;
        });
        var expiry=LocalDate.now().plusMonths(3);
        db.update("UPDATE udi_trace_code SET risk_level='high' WHERE trace_code_id=(SELECT trace_code_id FROM quota_package_label WHERE label_id=?)",label);
        assertThatThrownBy(()->tx.execute(s->peer.exchange(new PeerStockService.Exchange(code,source,code,BigDecimal.valueOf(2),"新批",expiry,null,null,code)))).hasMessageContaining("风险");
        assertThat(value("SELECT COUNT(*) FROM free_exchange WHERE label_id=?",label)).isZero();
        db.update("UPDATE udi_trace_code SET risk_level='normal' WHERE trace_code_id=(SELECT trace_code_id FROM quota_package_label WHERE label_id=?)",label);
        assertThatThrownBy(()->tx.execute(s->peer.exchange(new PeerStockService.Exchange(code,source,code,BigDecimal.ONE,"新批",expiry,null,null,code)))).hasMessageContaining("整包");
        long exchange=tx.execute(s->peer.exchange(new PeerStockService.Exchange(code,source,code,BigDecimal.valueOf(2),"新批",expiry,null,null,code)));
        assertThat(value("SELECT COUNT(*) FROM free_exchange x JOIN quota_package_label_source q ON q.batch_id=x.replacement_batch_id AND q.label_id=x.label_id WHERE x.exchange_id=? AND x.label_id=? AND x.original_item_id=?",exchange,label,item)).isOne();
        tx.executeWithoutResult(status->{
            long replacement=value("SELECT replacement_batch_id FROM free_exchange WHERE exchange_id=?",exchange);
            long use=insert("""
                    INSERT INTO department_consumption(consumption_no,dept_id,warehouse_id,consumption_type,status,consume_by,related_biz_type,related_biz_id)
                    VALUES (?,?,?,'department_consumption','confirmed',1,'quota_package_label',?)
                    """,code,dept,source,label);
            db.update("""
                    INSERT INTO department_consumption_item(consumption_id,product_id,batch_id,quantity,unit_price,amount,trace_code_id)
                    SELECT ?,product_id,?,2,10,20,trace_code_id FROM quota_package_label WHERE label_id=?
                    """,use,replacement,label);
            assertThat(settlements.generateForConsumption(use)).isEmpty();
        });
        assertThat(value("SELECT COUNT(*) FROM settlement_bill_item WHERE product_id=?",product)).isOne();
        assertThat(quantity(source)).isEqualTo(12);
    }
    @Test void equalExchangeRetainsOriginalLineAndDoesNotBillTwice() {
        long item=receipt(2);
        var request=new PeerStockService.Exchange(code,source,code,BigDecimal.valueOf(2),"新批号",LocalDate.now().plusYears(1));
        long id=tx.execute(status->peer.exchange(request));
        assertThat(quantity(source)).isEqualTo(12);
        long replacement=value("SELECT replacement_batch_id FROM free_exchange WHERE exchange_id=? AND original_item_id=?",id,item);
        assertThat(value("SELECT SUM(qty) FROM loose_settled_delta WHERE batch_id=?",replacement)).isEqualTo(2);
        assertThat(value("SELECT COUNT(*) FROM settlement_bill_item WHERE product_id=?",product)).isOne();
        assertThat(value("SELECT COUNT(*) FROM inventory_event WHERE source_biz_type='free_exchange' AND source_biz_id=?",id)).isEqualTo(2);
        assertThat(peer.options(true).get("rows")).isNotNull();
    }
}
