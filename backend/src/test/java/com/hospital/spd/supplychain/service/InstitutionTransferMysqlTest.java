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
class InstitutionTransferMysqlTest {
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
        user=1;
        code=UUID.randomUUID().toString().replace("-","");
        tx.executeWithoutResult(status->{
            insert("INSERT INTO campus(campus_code,campus_name) VALUES (?,?)",code,code);
            campus=insert("INSERT INTO campus(campus_code,campus_name) VALUES (?,?)",code+"B",code+"B");
            String wh="INSERT INTO warehouse(warehouse_code,warehouse_name,warehouse_type,campus_name,manager_user_id) VALUES (?,?,'中心库',?,?)";
            source=insert(wh,code,code,code,3);
            target=insert(wh,code+"B",code+"B",code+"B",4);
            long category=insert("INSERT INTO product_category(category_code,category_name,level) VALUES (?,?,1)",code,code);
            product=insert("INSERT INTO product(product_code,product_name,spec_model,category_id,unit,is_high_value) VALUES (?,?,'测试',?,'件',0)",code,code,category);
            batch=insert("INSERT INTO inventory_batch(system_batch_no,product_id,batch_unit_price) VALUES (?,?,10)",code,product);
            db.update("INSERT INTO inventory_balance(warehouse_id,product_id,batch_id,available_qty) VALUES (?,?,?,10)",source,product,batch);
        });
    }
    void configure() {
        tx.executeWithoutResult(status->{
            service.assign(campus,"SECOND");
            service.publish(new InstitutionTransferService.Terms("HOSPITAL",code,new BigDecimal("12.333333"),"campus"));
            service.publish(new InstitutionTransferService.Terms("SECOND",code,new BigDecimal("15"),"institution"));
        });
    }
    @Test void termsAreRequiredAndChangesInvalidatePendingTickets() {
        tx.executeWithoutResult(status->service.assign(campus,"SECOND"));
        assertThatThrownBy(()->ticket(1)).hasMessageContaining("调拨单价");
        configure();
        long id=ticket(3);
        act(2,id,"approve");
        act(3,id,"send");
        var revision=new InstitutionTransferService.Terms("SECOND",code,BigDecimal.TEN,"campus");
        assertThatThrownBy(()->service.publish(revision)).isInstanceOf(org.springframework.security.access.AccessDeniedException.class);
        user=1;
        tx.executeWithoutResult(status->service.publish(revision));
        assertThatThrownBy(()->act(4,id,"receive")).hasMessageContaining("重新授权");
        assertThat(available(target)).isZero();
        act(1,id,"cancel");
    }
    @SuppressWarnings("unchecked")
    Map<String,Object> termsFor(long actor,long id) {
        user=actor;
        return ((List<Map<String,Object>>)service.options().get("rows")).stream()
                .filter(r->((Number)r.get("id")).longValue()==id).findFirst().orElseThrow();
    }
    long ticket(int quantity) {
        return tx.execute(status->service.authorize(new InstitutionTransferService.Request(
                source,target,code,BigDecimal.valueOf(quantity),LocalDate.now().plusDays(2))));
    }
    void act(long actor,long id,String action) {
        user=actor;
        tx.executeWithoutResult(status->service.act(id,action));
    }
    long available(long warehouse) {
        return db.queryForObject("SELECT COALESCE(SUM(available_qty),0) FROM inventory_balance WHERE warehouse_id=? AND product_id=?",Long.class,warehouse,product);
    }
    @Test void independentInstitutionRequiresExactlyOneCompleteAuthorization() {
        movement.transferAvailableFifo(source,target,product,BigDecimal.ONE,"warehouse_transfer",1L,"同院跨区");
        InstitutionTransferService.requireInternal(db,source,target);
        assertThat(available(target)).isOne();
        configure();
        assertThatThrownBy(()->InstitutionTransferService.requireInternal(db,source,target)).hasMessageContaining("跨机构");
        assertThatThrownBy(()->movement.transferSpecificBatch(source,target,product,batch,BigDecimal.ONE,"warehouse_transfer",2L,"未授权")).hasMessageContaining("跨机构");
        long id=ticket(3);
        assertThatThrownBy(()->movement.transferAvailableFifo(source,target,product,BigDecimal.ONE,"institution_transfer",id,"未完成")).hasMessageContaining("跨机构");
        assertThatThrownBy(()->act(1,id,"approve")).hasMessageContaining("另一名");
        assertThatThrownBy(()->act(3,id,"send")).hasMessageContaining("先审批");
        act(2,id,"approve");
        assertThatThrownBy(()->act(4,id,"send")).isInstanceOf(org.springframework.security.access.AccessDeniedException.class);
        act(3,id,"send");
        assertThat(available(target)).isOne();
        act(4,id,"receive");
        assertThat(available(source)).isEqualTo(6);
        assertThat(available(target)).isEqualTo(4);
        assertThat(db.queryForList("SELECT amount FROM institution_transfer_settlement WHERE transfer_id=? ORDER BY direction DESC",BigDecimal.class,id))
                .containsExactly(new BigDecimal("37.00"),new BigDecimal("45.00"));
        var sent=termsFor(3,id);
        assertThat((BigDecimal)sent.get("sourceAmount")).isEqualByComparingTo("37.00");
        assertThat(sent.get("sourceScope")).isEqualTo("campus");
        assertThat(sent.get("targetAmount")).isNull();
        var received=termsFor(4,id);
        assertThat((BigDecimal)received.get("targetAmount")).isEqualByComparingTo("45.00");
        assertThat(received.get("targetScope")).isEqualTo("institution");
        assertThat(received.get("sourceAmount")).isNull();
        assertThatThrownBy(()->act(4,id,"receive")).hasMessageContaining("已处理");
        assertThat(db.queryForObject("SELECT COUNT(*) FROM inventory_event WHERE source_biz_type='institution_transfer' AND source_biz_id=?",Long.class,id)).isEqualTo(2);
    }
    long addUnit(String unique,long unitBatch) {
        return tx.execute(status->{
            long trace=insert("""
                    INSERT INTO udi_trace_code(udi_code,unique_code,trace_scope,product_code,product_name,
                        current_location,current_status,risk_level,last_event_time)
                    VALUES (?,?,'high_value',?,'调拨耗材',?,'in_stock','normal',NOW())
                    """,unique,unique,code,code);
            db.update("""
                    INSERT INTO inventory_batch_trace_code(batch_id,trace_code_id,receiving_item_id,current_warehouse_id,lifecycle_status)
                    VALUES (?,?,0,?,'in_stock')
                    """,unitBatch,trace,source);
            return trace;
        });
    }
    long tracedTicket(String... codes) {
        return tx.execute(status->service.authorize(new InstitutionTransferService.Request(
                source,target,code,BigDecimal.valueOf(codes.length),LocalDate.now().plusDays(2),List.of(codes))));
    }
    @Test void highValueMovesOnlyAuthorizedUnitAndLinksBothEvents() {
        configure();
        db.update("UPDATE product SET is_high_value=1 WHERE product_id=?",product);
        long untouched=addUnit(code+"A",batch);
        long selectedBatch=tx.execute(status->insert("INSERT INTO inventory_batch(system_batch_no,product_id,batch_unit_price) VALUES (?,?,10)",code+"-2",product));
        db.update("INSERT INTO inventory_balance(warehouse_id,product_id,batch_id,available_qty) VALUES (?,?,?,1)",source,product,selectedBatch);
        long selected=addUnit(code+"B",selectedBatch);
        assertThatThrownBy(()->ticket(1)).hasMessageContaining("逐件扫码");
        assertThatThrownBy(()->tracedTicket(code+"B",code+"B")).hasMessageContaining("重复");
        long id=tracedTicket(code+"B");
        assertThatThrownBy(()->tracedTicket(code+"B")).hasMessageContaining("已有有效");
        act(2,id,"approve");
        assertThatThrownBy(()->act(2,id,"approve")).hasMessageContaining("重复");
        act(3,id,"send");
        assertThat(available(target)).isZero();
        act(4,id,"receive");
        assertThatThrownBy(()->act(4,id,"receive")).hasMessageContaining("已处理");
        assertThat(available(source)).isEqualTo(10);
        assertThat(available(target)).isOne();
        String location="SELECT current_warehouse_id FROM inventory_batch_trace_code WHERE trace_code_id=?";
        assertThat(db.queryForObject(location,Long.class,untouched)).isEqualTo(source);
        assertThat(db.queryForObject(location,Long.class,selected)).isEqualTo(target);
        assertThat(db.queryForList("""
                SELECT e.event_type FROM inventory_event e JOIN inventory_event_trace_code t USING(event_id)
                 WHERE e.source_biz_type='institution_transfer' AND e.source_biz_id=? AND e.batch_id=?
                   AND t.trace_code_id=? AND t.linked_quantity=1 ORDER BY e.event_id
                """,String.class,id,selectedBatch,selected)).containsExactly("warehouse_transfer_out","warehouse_transfer_in");
        assertThat(db.queryForObject("SELECT COUNT(*) FROM udi_trace_event WHERE trace_code_id=? AND event_type='institution_transfer' AND biz_no=?",Long.class,selected,"IT-"+id)).isOne();
    }
    @Test void staleSecondUnitRollsBackBothMovesAndFinalConfirmation() {
        configure();
        db.update("UPDATE product SET is_high_value=1 WHERE product_id=?",product);
        long first=addUnit(code+"A",batch);
        long second=addUnit(code+"B",batch);
        long id=tracedTicket(code+"A",code+"B");
        act(2,id,"approve");
        act(4,id,"receive");
        db.update("UPDATE inventory_batch_trace_code SET lifecycle_status='delivery_picked' WHERE trace_code_id=?",second);
        assertThatThrownBy(()->act(3,id,"send")).hasMessageContaining("唯一码不可调拨");
        assertThat(available(source)).isEqualTo(10);
        assertThat(available(target)).isZero();
        assertThat(db.queryForObject("SELECT current_warehouse_id FROM inventory_batch_trace_code WHERE trace_code_id=?",Long.class,first)).isEqualTo(source);
        assertThat(db.queryForObject("SELECT COUNT(*) FROM inventory_event WHERE source_biz_type='institution_transfer' AND source_biz_id=?",Long.class,id)).isZero();
        assertThat(db.queryForObject("SELECT COUNT(*) FROM institution_transfer WHERE transfer_id=? AND executed_at IS NULL AND source_confirmed_by IS NULL",Long.class,id)).isOne();
    }

    @Test void shortageRollsBackLastConfirmationAndRevocationBlocksRetry() {
        configure();
        long id=ticket(11);
        act(2,id,"approve");
        act(4,id,"receive");
        assertThatThrownBy(()->act(3,id,"send")).hasMessageContaining("不足");
        assertThat(available(source)).isEqualTo(10);
        assertThat(available(target)).isZero();
        assertThat(db.queryForObject("SELECT COUNT(*) FROM institution_transfer WHERE transfer_id=? AND executed_at IS NULL AND source_confirmed_by IS NULL AND target_confirmed_by=4",Long.class,id)).isOne();
        act(1,id,"cancel");
        assertThatThrownBy(()->act(3,id,"send")).hasMessageContaining("已处理");
    }
}
