package com.hospital.spd.supplychain.service;

import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import java.util.*;
import static org.assertj.core.api.Assertions.*;

@SpringBootTest
@EnabledIfEnvironmentVariable(named="SPD_MYSQL_INTEGRATION_TESTS",matches="true")
class FreezeBoundaryMysqlTest {
    static IsolatedMysqlDatabase database;
    @DynamicPropertySource static void register(DynamicPropertyRegistry registry) {
        database=new IsolatedMysqlDatabase();
        database.register(registry);
    }
    @AfterAll static void cleanup() { if (database!=null) database.close(); }
    @AfterEach void reset() { RequestContextHolder.resetRequestAttributes(); }
    @Autowired JdbcTemplate db;
    @Autowired OperationalRiskModule risks;
    @Autowired DailyInventorySummaryService summary;
    String code=UUID.randomUUID().toString().replace("-","");
    long batch;
    private void actor(long id) {
        var request=new MockHttpServletRequest();
        request.setAttribute("currentUserId",id);
        request.setAttribute("currentUsername","fixture");
        request.setAttribute("currentRoles",List.of("ROLE_ADMIN"));
        request.setAttribute("currentDataScope",1);
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
    }
    @BeforeEach void setup() {
        actor(1);
        db.update("INSERT INTO product_category(category_code,category_name,level) VALUES (?,?,1)",code,code);
        db.update("INSERT INTO product(product_code,product_name,spec_model,category_id,unit,is_high_value) SELECT ?,?,'测试',category_id,'支',0 FROM product_category WHERE category_code=?",code,code,code);
        db.update("INSERT INTO inventory_batch(system_batch_no,product_id,batch_unit_price) SELECT ?,product_id,10 FROM product WHERE product_code=?",code,code);
        batch=db.queryForObject("SELECT batch_id FROM inventory_batch WHERE system_batch_no=?",Long.class,code);
        for(int i=1;i<=2;i++){
            db.update("INSERT INTO warehouse(warehouse_code,warehouse_name,warehouse_type,campus_name) VALUES (?,?,?,'测试院区')",code+i,code+i,i==1?"中心库":"二级库");
            db.update("""
                INSERT INTO inventory_balance(warehouse_id,product_id,batch_id,available_qty)
                SELECT warehouse_id,product_id,batch_id,? FROM warehouse CROSS JOIN inventory_batch
                 WHERE warehouse_code=? AND batch_id=?
                """,i*5,code+i,batch);
        }
    }
    @Test void qualityQuantityAndLossPolicy() {
        var rules=new OperationalRules(db);
        db.update("UPDATE system_config SET config_value=JSON_OBJECT('破损',JSON_ARRAY('supplier')) WHERE config_key='stock.loss_owners'");
        db.update("UPDATE system_config SET config_value=JSON_OBJECT('破损/一般','quantity') WHERE config_key='quality.freeze_rules'");
        try {
            rules.checkOwner("破损","supplier");
            assertThatThrownBy(()->rules.checkOwner("破损","department")).isInstanceOf(IllegalArgumentException.class);
            var req=new HashMap<String,Object>(Map.of("businessType","isolate","qualityType","破损",
                    "qualityLevel","一般","scope","secondary","warehouseName",code+"2","productCode",code,
                    "batchNo",code,"reason","抽检","freezeQty","11"));
            assertThatThrownBy(()->risks.createRecall(req)).isInstanceOf(IllegalArgumentException.class);
            req.put("freezeQty","3");
            var result=risks.createRecall(req);
            assertThat(result.get("affectedQty").toString()).isEqualTo("3");
            assertThat(db.queryForObject("SELECT SUM(available_qty) FROM inventory_balance WHERE batch_id=?",Long.class,batch)).isEqualTo(12);
            assertThat(db.queryForObject("SELECT SUM(isolated_qty) FROM inventory_balance WHERE batch_id=?",Long.class,batch)).isEqualTo(3);
        } finally {
            db.update("UPDATE system_config SET config_value=JSON_OBJECT() WHERE config_key IN ('quality.freeze_rules','stock.loss_owners')");
        }
    }

    private String freeze(boolean all,String kind) {
        var doc=risks.createRecall(Map.of("businessType","isolate","freezeKind",kind,"scope",all?"all":"secondary",
            "warehouseName",all?"":code+"2","productCode",code,"batchNo",code,"reason","重叠冻结验收"));
        assertThat((java.math.BigDecimal)doc.get("affectedQty")).isEqualByComparingTo(all?"15":"10");
        return doc.get("recallNo").toString();
    }
    private void release(String no) {
        actor(1);
        risks.releaseFreeze(no,"request");
        actor(2);
        risks.releaseFreeze(no,"approve");
    }
    private void check(int available) {
        assertThat(db.queryForObject("SELECT SUM(available_qty) FROM inventory_balance WHERE batch_id=?",Integer.class,batch)).isEqualTo(available);
        assertThat(db.queryForObject("SELECT SUM(isolated_qty) FROM inventory_balance WHERE batch_id=?",Integer.class,batch)).isEqualTo(15-available);
        assertThat(db.queryForObject("SELECT SUM(qty_change) FROM inventory_event WHERE batch_id=?",Integer.class,batch)).isEqualTo(available-15);
    }
    @Test void localThenAllRetainsLocalUntilLastRelease() {
        String local=freeze(false,"management");
        check(5);
        String all=freeze(true,"management");
        check(0);
        release(all);
        check(5);
        release(local);
        check(15);
        var yesterday=db.queryForObject("SELECT CURRENT_DATE-INTERVAL 1 DAY",java.time.LocalDate.class);
        summary.regenerate(yesterday);
        assertThat(db.queryForObject("""
            SELECT SUM(closing_quantity) FROM inventory_daily_summary WHERE batch_id=? AND business_date=?
            """,Integer.class,batch,yesterday)).isEqualTo(15);
        assertThat(db.queryForObject("SELECT COUNT(*) FROM inventory_event WHERE batch_id=? AND event_type='recall_isolate'",Integer.class,batch)).isEqualTo(2);
    }
    @Test void qualityHoldSurvivesManagementApproval() {
        String all=freeze(true,"management");
        var preview=risks.recallInventory(Map.of("businessType","isolate","scope","secondary",
                "warehouseName",code+"2","productCode",code));
        assertThat((List<?>)preview.get("rows")).isEmpty();
        var held=(List<?>)preview.get("frozen");
        assertThat(held).hasSize(1);
        assertThat(((Map<?,?>)held.get(0)).get("systemBatchNo")).isEqualTo(code);
        assertThat(risks.recallInventory(Map.of("businessType","recall","scope","all","productCode",code)))
                .doesNotContainKey("frozen");
        String local=freeze(false,"quality");
        check(0);
        release(all);
        check(5);
        assertThatThrownBy(()->risks.releaseFreeze(local,"request")).hasMessageContaining("质量");
        check(5);
    }
}
