package com.hospital.spd.supplychain.service;

import com.hospital.spd.common.OperatorContext;
import com.hospital.spd.specialty.service.QuotaPackageTraceFlowService;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.annotation.Transactional;
import static org.assertj.core.api.Assertions.*;

@SpringBootTest
@Transactional
@EnabledIfEnvironmentVariable(named="SPD_MYSQL_INTEGRATION_TESTS",matches="true")
class LowUnitTraceMysqlTest {
    static IsolatedMysqlDatabase database;
    @DynamicPropertySource static void register(DynamicPropertyRegistry registry) {
        database=new IsolatedMysqlDatabase();
        database.register(registry);
    }
    @AfterAll static void cleanup() { if(database!=null) database.close(); }
    @Autowired JdbcTemplate db;
    @Autowired QuotaPackageTraceFlowService trace;
    private long last(){return db.queryForObject("SELECT LAST_INSERT_ID()",Long.class);}
    private LowUnitTraceService as(long id) {
        return new LowUnitTraceService(db,()->new OperatorContext(id,"fixture",null,List.of("ROLE_ADMIN"),null,1));
    }

    @Test void oneIdentitySurvivesCorrectionAndUnpacking() {
        assertThat(db.queryForObject("SELECT DATABASE()",String.class)).matches("spd_test_[0-9a-f]{32}");
        String k=UUID.randomUUID().toString().replace("-","");
        db.update("INSERT INTO warehouse(warehouse_code,warehouse_name,warehouse_type,campus_name) VALUES (?,?,'中心库','北')",k,k);
        long w=last();
        db.update("INSERT INTO product_category(category_code,category_name,level) VALUES (?, ?,1)",k,k);
        db.update("INSERT INTO product(product_code,product_name,spec_model,category_id,unit,is_high_value) VALUES (?,?,'常规',?,'件',0)",k,k,last());
        long product=last();
        db.update("INSERT INTO inventory_batch(system_batch_no,product_id,batch_unit_price) VALUES (?,?,10)",k,product);
        long batch=last();
        db.update("INSERT INTO quota_package_template(template_code,template_name,version_no,is_current,status) VALUES (?, ?,1,1,1)",k,k);
        long template=last();
        db.update("INSERT INTO quota_package_template_item(template_id,product_id,quantity,unit) VALUES (?,?,2,'包')",template,product);
        db.update("INSERT INTO quota_package_label(label_no,template_id,warehouse_id,product_id,package_quantity,status) VALUES (?,?,?,?,2,'available')",k,template,w,product);
        long label=last();
        db.update("INSERT INTO quota_package_label_source(label_id,batch_id,source_qty,unit_price,warehouse_id) VALUES (?,?,2,10,?)",label,batch,w);
        long parent=trace.ensureTrace(label);
        var actor=as(1);
        assertThatThrownBy(()->actor.register(parent,List.of(k+"A"))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(()->actor.register(parent,List.of(k+"A",k+"A"))).isInstanceOf(IllegalArgumentException.class);
        actor.register(parent,List.of(k+"A",k+"B"));
        long child=db.queryForObject("SELECT trace_code_id FROM udi_trace_code WHERE udi_code=?",Long.class,k+"A");
        long ticket=((Number)actor.correct(child,k+"C","原码不清晰").get("correctionId")).longValue();
        assertThatThrownBy(()->actor.review(ticket,true)).isInstanceOf(AccessDeniedException.class);
        assertThat(db.queryForObject("SELECT udi_code FROM udi_trace_code WHERE trace_code_id=?",String.class,child)).isEqualTo(k+"A");
        as(2).review(ticket,true);
        assertThatThrownBy(()->as(2).review(ticket,true)).isInstanceOf(IllegalArgumentException.class);
        assertThat(db.queryForObject("SELECT udi_code FROM udi_trace_code WHERE trace_code_id=?",String.class,child)).isEqualTo(k+"C");
        trace.transitionLabel(label,"unpacked","quota_unpack","解包",k,null,null,null,30);
        assertThat(db.queryForObject("SELECT COUNT(*) FROM low_unit_package WHERE parent_trace_id=? AND released_at IS NOT NULL",Integer.class,parent)).isEqualTo(2);
        assertThat(db.queryForObject("SELECT current_status FROM udi_trace_code WHERE trace_code_id=?",String.class,child)).isEqualTo("unpacked");
        var detail=new UdiTraceabilityService(db).detail(k+"C");
        assertThat((List<?>)detail.get("relations")).hasSize(1);
    }
}
