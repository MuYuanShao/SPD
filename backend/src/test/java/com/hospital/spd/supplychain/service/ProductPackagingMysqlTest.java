package com.hospital.spd.supplychain.service;

import com.hospital.spd.masterdata.service.ProductPackagingService;
import com.hospital.spd.masterdata.service.ProductPackagingService.Change;
import com.hospital.spd.masterdata.service.ProductPackagingService.Level;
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

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.*;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = "server.address=127.0.0.1")
@EnabledIfEnvironmentVariable(named = "SPD_MYSQL_INTEGRATION_TESTS", matches = "true")
class ProductPackagingMysqlTest {
    static IsolatedMysqlDatabase database;
    @DynamicPropertySource static void isolated(DynamicPropertyRegistry registry) {
        database = new IsolatedMysqlDatabase();
        database.register(registry);
    }
    @AfterAll static void close() { if (database != null) database.close(); }
    @AfterEach void reset() { RequestContextHolder.resetRequestAttributes(); }
    @Autowired JdbcTemplate db;
    @Autowired ProductPackagingService packaging;
    @Autowired OperationalRequisitionModule requisitions;
    String code;
    long product, department;

    @BeforeEach void fixture() {
        var request = new MockHttpServletRequest();
        request.setAttribute("currentUserId", 1L);
        request.setAttribute("currentUsername", "packaging-test");
        request.setAttribute("currentRoles", List.of("ROLE_ADMIN"));
        request.setAttribute("currentDataScope", 1);
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
        code = "PK" + UUID.randomUUID().toString().replace("-", "");
        db.update("INSERT INTO campus(campus_code,campus_name) VALUES(?,?)",code,code);
        db.update("INSERT INTO sys_dept(dept_code,dept_name,campus_name) VALUES(?,?,?),(?,?,?)",
                code,code,code,code+"B",code+"B",code);
        department = id("SELECT dept_id FROM sys_dept WHERE dept_code=?",code);
        db.update("INSERT INTO product_category(category_code,category_name,level) VALUES(?,?,1)",code,code);
        long category = id("SELECT category_id FROM product_category WHERE category_code=?",code);
        db.update("""
                INSERT INTO product(product_code,product_name,spec_model,category_id,unit,purchase_price)
                VALUES(?,?,'测试',?,'支',1.234567),(?,?,'测试',?,'支',2)
                """,code,code,category,code+"B",code+"B",category);
        product = id("SELECT product_id FROM product WHERE product_code=?",code);
    }

    private long id(String sql,Object... args) { return db.queryForObject(sql,Long.class,args); }
    private Change change(String scope,int previous,int box,boolean partial) {
        return new Change(scope,previous,"包装规格调整",partial,List.of(
                new Level("支",1,List.of(code+"U")),
                new Level("盒",box,List.of(code+"A",code+"Z")),
                new Level("箱",3,List.of(code+"C"))));
    }
    private long publish(Change change) {
        return ((Number)packaging.save(code,change).get("versionId")).longValue();
    }

    @Test void departmentOverridePreservesHospitalFallbackAndOriginalPrices() {
        long hospital = publish(change("",0,10,false));
        long local = publish(change(code,0,6,true));
        var carton = packaging.convert(code,code+"B",code+"C",null,null);
        assertThat(carton).containsEntry("quantity",30L).containsEntry("deptCode","")
                .containsEntry("unitPrice",new BigDecimal("1.234567")).containsEntry("amount",new BigDecimal("37.04"));
        assertThat(packaging.convert(code,code,code+"C",null,null)).containsEntry("quantity",18L);
        assertThat(packaging.convert(code,code,code+"A",7L,null))
                .isEqualTo(packaging.convert(code,code,code+"Z",7L,null)).containsEntry("amount",new BigDecimal("8.64"));
        assertThatIllegalArgumentException().isThrownBy(() -> packaging.convert(code,code+"B",code+"A",7L,null));
        db.update("UPDATE product SET purchase_price=2 WHERE product_id=?",product);
        assertThat(packaging.convert(code,"",code+"A",null,null)).containsEntry("amount",new BigDecimal("20.00"));
        assertThat(packaging.convert(code,"",code+"A",null,hospital)).containsEntry("amount",new BigDecimal("12.35"));
        publish(change(code,1,12,false));
        assertThat(packaging.convert(code,code,code+"A",null,local)).containsEntry("quantity",6L)
                .containsEntry("amount",new BigDecimal("7.41"));
        assertThat(packaging.convert(code,code,code+"A",null,null)).containsEntry("quantity",12L);
        assertThat((List<?>)packaging.list(code).get("versions")).hasSize(3);
        assertThat(id("SELECT COUNT(*) FROM factory_pack_version WHERE product_id=? AND active=1",product)).isEqualTo(2);
    }

    @Test void invalidLevelsOrBarcodeOwnershipConflictsNeverInvalidateCurrentVersion() {
        long original = publish(change("",0,10,false));
        assertThatIllegalArgumentException().isThrownBy(() -> publish(change("",0,11,false)));
        assertThatIllegalArgumentException().isThrownBy(() -> publish(change("",1,Integer.MAX_VALUE,false)));
        assertThatIllegalArgumentException().isThrownBy(() -> publish(new Change("",1,"重复",false,List.of(
                new Level("支",1,List.of(code)),new Level("箱",10,List.of(code))))));
        assertThatIllegalArgumentException().isThrownBy(() -> packaging.save(code+"B",new Change("",0,"冲突",false,
                List.of(new Level("支",1,List.of("0"+code,code+"U"))))));
        assertThat(id("SELECT COUNT(*) FROM factory_pack_code_owner WHERE barcode=?","0"+code)).isZero();
        assertThatIllegalArgumentException().isThrownBy(() -> packaging.convert(code+"B","",code+"A",null,original));
        assertThat(packaging.convert(code,"",code+"C",null,null)).containsEntry("quantity",30L);
        assertThat(id("SELECT COUNT(*) FROM factory_pack_version WHERE product_id=?",product)).isOne();
    }

    @Test void looseRequisitionBindsOriginalLevelAndRejectsStaleOrPartialResubmission() {
        db.update("""
                INSERT INTO warehouse(warehouse_code,warehouse_name,warehouse_type,campus_name,dept_id)
                VALUES(?,?,'中心库',?,NULL),(?,?,'科室库',?,?)
                """,code,code,code,code+"B",code+"B",code,department);
        long source = id("SELECT warehouse_id FROM warehouse WHERE warehouse_code=?",code);
        long target = id("SELECT warehouse_id FROM warehouse WHERE warehouse_code=?",code+"B");
        db.update("INSERT INTO department_warehouse_catalog(dept_id,warehouse_id,product_id,source_type) VALUES (?,?,?,'manual')",
                department,target,product);
        long version=publish(change(code,0,10,false));
        var line = new java.util.HashMap<String,Object>(Map.of("productCode",code,"quantity",10,"requisitionMode","loose",
                "factoryVersionId",version,"factoryBarcode",code+"Z"));
        Map<String,Object> body = Map.of("deptCode",code,"sourceWarehouseId",source,
                "destinationWarehouseId",target,"items",List.of(line));
        requisitions.createRequisition(body);
        line.put("quantity",9);
        assertThatIllegalArgumentException().isThrownBy(() -> requisitions.createRequisition(body));
        line.put("quantity",10);
        publish(change(code,1,5,false));
        assertThatIllegalArgumentException().isThrownBy(() -> requisitions.createRequisition(body));
        assertThat(id("SELECT COUNT(*) FROM department_requisition WHERE dept_id=?",department)).isOne();
        assertThat(id("""
                SELECT COUNT(*) FROM department_requisition_item i
                JOIN factory_pack_level l ON l.level_id=i.factory_level_id
                WHERE i.product_id=? AND i.factory_barcode=? AND i.item_type='loose'
                  AND i.quota_template_id IS NULL AND l.version_id=? AND l.base_qty=10
                  AND i.quantity=10 AND i.unit_price=1.234567 AND i.amount=12.35
                """,product,code+"Z",version)).isOne();
    }
}
