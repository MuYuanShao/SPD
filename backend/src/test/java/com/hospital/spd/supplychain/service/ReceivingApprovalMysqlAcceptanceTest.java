package com.hospital.spd.supplychain.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.hospital.spd.integration.McpPhase3Delivery;
import com.hospital.spd.integration.McpUploadJob;
import com.hospital.spd.system.AiAssistantService;
import com.hospital.spd.system.service.DailyInventorySummaryJob;
import com.hospital.spd.system.service.DailyQuotaStatisticsJob;
import com.hospital.spd.system.service.SystemNoticeService;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.flyway.FlywayMigrationStrategy;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.net.URI;
import java.net.http.*;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.time.Duration;
import java.time.LocalDate;
import java.util.*;

import static org.assertj.core.api.Assertions.assertThat;

/** Opt-in only. An owned, disposable server is required; never run with a business datasource. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "server.address=127.0.0.1", "spd.mobile.enabled=false", "spd.ai.base-url=http://127.0.0.1:1",
        "spd.jobs.inventory-summary.cron=-", "spd.jobs.daily-quota.cron=-"})
@ActiveProfiles("local")
@Import(ReceivingApprovalMysqlAcceptanceTest.StagedMigration.class)
@MockitoBean(types = {McpUploadJob.class, McpPhase3Delivery.class, DailyInventorySummaryJob.class,
        DailyQuotaStatisticsJob.class, AiAssistantService.class, SystemNoticeService.class})
@EnabledIfEnvironmentVariable(named="SPD_RECEIVING_ISOLATED_TESTS", matches="true")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class ReceivingApprovalMysqlAcceptanceTest {
    static IsolatedMysqlDatabase database;
    static final String ACTIONS = "('receiving-order:read','receiving-order:approve','receiving-order:reject')";
    static final String GRANTS = """
        SELECT CONCAT(r.role_code, ':', p.perm_code) FROM sys_role_perm rp
        JOIN sys_role r ON r.role_id=rp.role_id JOIN sys_permission p ON p.perm_id=rp.perm_id
        """;
    static final String SCOPE = """
        SELECT f.flow_id,f.data_scope,s.step_id,s.data_scope AS step_scope,s.allow_self_approve,s.role_id
        FROM approval_flow f JOIN approval_flow_step s ON s.flow_id=f.flow_id
        WHERE f.feature_code='receiving-acceptance' AND f.node_code='receiving-approval'
          AND f.status=1 AND f.deleted=0 AND s.status=1 ORDER BY f.flow_id,s.step_id
        """;
    static Path data;
    @DynamicPropertySource
    static void register(DynamicPropertyRegistry properties) throws Exception {
        String url = System.getenv("SPD_TEST_MYSQL_URL");
        assertThat(url).matches("jdbc:mysql://127[.]0[.]0[.]1:[1-6][0-9]{4}/");
        data = Path.of(System.getenv("SPD_TEST_MYSQL_DATADIR")).toRealPath();
        assertThat(data.getFileName().toString()).isEqualTo("data");
        assertThat(data.getParent().getFileName().toString()).matches("mobile-mysql-[0-9a-f]{32}");
        assertThat(data.getParent().getParent()).isEqualTo(Path.of("..","output").toRealPath());
        try (var c = DriverManager.getConnection(url, System.getenv("SPD_TEST_MYSQL_USERNAME"),
                System.getenv("SPD_TEST_MYSQL_PASSWORD")); var st = c.createStatement();
             var rs = st.executeQuery("SELECT @@datadir")) {
            assertThat(rs.next()).isTrue();
            assertThat(Path.of(rs.getString(1)).toRealPath()).isEqualTo(data);
        }
        properties.add("spring.flyway.target", () -> "latest");
        database = new IsolatedMysqlDatabase();
        database.register(properties);
    }
    @AfterAll static void clean() { if (database != null) database.close(); }

    @TestConfiguration(proxyBeanMethods=false)
    static class StagedMigration {
        @Bean FlywayMigrationStrategy snapshotAndMigrate() {
            return flyway -> {
                var db = new JdbcTemplate(flyway.getConfiguration().getDataSource());
                assertThat(db.queryForObject("SELECT DATABASE()", String.class)).matches("spd_test_[a-f0-9]{32}");
                assertThat(Path.of(db.queryForObject("SELECT @@datadir",String.class)).toAbsolutePath().normalize()).isEqualTo(data);
                Flyway.configure().configuration(flyway.getConfiguration()).target("130").load().migrate();
                assertThat(flyway.info().current().getVersion().toString()).isEqualTo("130");
                var scope = db.queryForList(SCOPE);
                assertThat(scope).hasSize(1);
                // V76 defines the actions, V123 separates duties. The released V131 only
                // backfills purchase-order departments and must not change receiving permissions.
                var grants = db.queryForList(GRANTS, String.class);
                assertThat(grants).contains("approver:receiving-order:read",
                        "approver:receiving-order:approve", "approver:receiving-order:reject")
                        .doesNotContain("approver:receiving-order:create", "approver:receiving-order:update",
                                "warehouse:receiving-order:approve", "warehouse:receiving-order:reject",
                                "purchaser:receiving-order:approve", "purchaser:receiving-order:reject");
                String actions = """
                        SELECT p.perm_id, p.perm_code, p.perm_name, p.parent_id, p.sort_order
                        FROM sys_permission p JOIN sys_permission m ON m.perm_id=p.parent_id
                        WHERE m.perm_code='receiving-acceptance' AND m.status=1 AND m.deleted=0
                          AND p.status=1 AND p.deleted=0 AND p.perm_type=2 AND p.perm_code IN
                        """ + ACTIONS + " ORDER BY p.perm_id";
                var definitions = db.queryForList(actions);
                assertThat(definitions).hasSize(3);
                var upgrade = Flyway.configure().configuration(flyway.getConfiguration()).target("131").load();
                assertThat(upgrade.migrate().migrationsExecuted).isEqualTo(1);
                assertThat(upgrade.info().current().getScript()).isEqualTo("V131__purchase_order_dept.sql");
                assertThat(db.queryForObject("""
                        SELECT COUNT(*) FROM information_schema.columns
                        WHERE table_schema=DATABASE() AND table_name='purchase_order' AND column_name='dept_id'
                        """, Integer.class)).isOne();
                assertThat(upgrade.migrate().migrationsExecuted).isZero();
                assertThat(db.queryForList(GRANTS, String.class)).containsExactlyInAnyOrderElementsOf(grants);
                assertThat(db.queryForList(actions)).isEqualTo(definitions);
                assertThat(db.queryForList(SCOPE)).isEqualTo(scope);
                // Keep subsequent schema versions available to the normal application contract.
                flyway.migrate();
                flyway.validate();
            };
        }
    }

    @Autowired JdbcTemplate db;
    @Autowired ObjectMapper json;
    @LocalServerPort int port;
    final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(4)).build();
    final String code = "R"+UUID.randomUUID().toString().replace("-","").substring(0,12);
    String maker, approver, warehouse, purchaser, otherDept;
    final String makerPassword=UUID.randomUUID().toString();
    long supplier, department;
    final String base="/receiving-orders";

    private long id(String sql, Object... args) { return db.queryForObject(sql, Long.class, args); }

    @BeforeAll void fixtures() throws Exception {
        assertThat(port).isNotIn(1818,1820);
        assertThat(db.queryForObject("SELECT DATABASE()",String.class)).matches("spd_test_[a-f0-9]{32}");
        db.update("INSERT INTO campus (campus_code,campus_name) VALUES (?,?)",code,code);
        db.update("INSERT INTO sys_dept (dept_code,dept_name,campus_name) VALUES (?,?,?),(?,?,?)",code,code,code,code+"B",code+"B",code);
        department=id("SELECT dept_id FROM sys_dept WHERE dept_code=?",code);
        db.update("INSERT INTO warehouse (warehouse_code,warehouse_name,warehouse_type,campus_name,dept_id,receiving_enabled) VALUES (?,?,'中心库',?,?,1)",code,code,code,department);
        db.update("""
            INSERT INTO supplier (supplier_code,supplier_name,credit_code,supplier_type,contact_name,contact_phone,approval_status,status)
            VALUES (?,?,?,'配送商','测试','00000000000','approved',1)
            """, code,code,code+"00000");
        supplier=id("SELECT supplier_id FROM supplier WHERE supplier_code=?",code);
        db.update("INSERT INTO product_category (category_code,category_name,level) VALUES (?,?,1)",code,code);
        db.update("""
            INSERT INTO product(product_code,product_name,spec_model,category_id,unit,supplier_id,purchase_price,min_purchase_qty)
            SELECT ?,?,'TEST',category_id,'个',?,2.5,1 FROM product_category WHERE category_code=?
            """,code,code,supplier,code);
        maker=account("M","admin",department);
        approver=account("A","approver",department);
        warehouse=account("W","warehouse",department);
        purchaser=account("P","purchaser",department);
        otherDept=account("B","approver",id("SELECT dept_id FROM sys_dept WHERE dept_code=?",code+"B"));
    }
    private String account(String suffix,String role,long dept) throws Exception {
        String user=code+suffix, pass=suffix.equals("M") ? makerPassword : UUID.randomUUID().toString();
        db.update("INSERT INTO sys_user(username,password,real_name,dept_id) VALUES (?,?,?,?)", user,new BCryptPasswordEncoder().encode(pass),user,dept);
        assertThat(db.update("""
            INSERT INTO sys_user_role(user_id,role_id) SELECT user_id,role_id FROM sys_user CROSS JOIN sys_role
            WHERE username=? AND role_code=? AND sys_role.status=1 AND sys_role.deleted=0
            """,user,role)).isEqualTo(1);
        return ok("POST","/auth/login",null,Map.of("username",user,"password",pass)).path("token").asText();
    }
    private JsonNode request(String method,String path,String token,Object body,int expected) throws Exception {
        var r=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+"/api"+path))
                .timeout(Duration.ofSeconds(15)).header("Content-Type","application/json");
        if(token!=null) r.header("Authorization","Bearer "+token);
        var result=client.send(r.method(method,body==null?HttpRequest.BodyPublishers.noBody():
                HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body))).build(), HttpResponse.BodyHandlers.ofString());
        var response=json.readTree(result.body());
        assertThat(result.statusCode()).as("%s %s: %s",method,path,response.path("message")).isEqualTo(expected==403?403:200);
        assertThat(response.path("code").asInt(-1)).as("%s %s: %s",method,path,response.path("message")).isEqualTo(expected);
        return response;
    }
    private JsonNode ok(String method,String path,String token,Object body) throws Exception {
        return request(method,path,token,body,0).path("data");
    }
    private Map<String,Object> form() {
        return Map.of("sourceType","temporary","supplierId",supplier,"warehouseCode",code,"receivingType","normal","remark","隔离测试勿用",
                "items",List.of(Map.of("productCode",code,"productionBatchNo","TEST-"+UUID.randomUUID().toString().substring(0,8),
                        "productionDate",LocalDate.now().minusDays(1).toString(),"expireDate",LocalDate.now().plusYears(1).toString(),
                        "quantity",7,"qualifiedQuantity",7,"unqualifiedQuantity",0)));
    }
    private String create() throws Exception {
        String no=ok("POST",base,maker,form()).path("receivingNo").asText();
        assertThat(no).isNotBlank();
        return no;
    }
    private void verify(String no,String status,long qty) {
        assertThat(db.queryForObject("SELECT receiving_status FROM receiving_order WHERE receiving_no=?",String.class,no)).isEqualTo(status);
        long order=id("SELECT receiving_order_id FROM receiving_order WHERE receiving_no=?",no);
        assertThat(id("SELECT COUNT(*) FROM inventory_batch WHERE receiving_order_id=?",order)).isEqualTo(qty==0?0:1);
        assertThat(id("SELECT COUNT(*) FROM inventory_event WHERE source_biz_type='receiving_order' AND source_biz_id=?",order)).isEqualTo(qty==0?0:1);
        assertThat(id("SELECT COALESCE(SUM(b.available_qty),0) FROM inventory_balance b JOIN inventory_batch i ON b.batch_id=i.batch_id WHERE i.receiving_order_id=?",order)).isEqualTo(qty);
        if (status.equals("draft")) {
            assertThat(id("SELECT COUNT(*) FROM business_approval_run WHERE document_key=?","receiving-acceptance:receiving-approval:"+no)).isZero();
        } else {
            assertThat(db.queryForObject("SELECT status FROM business_approval_run WHERE document_key=?",String.class,"receiving-acceptance:receiving-approval:"+no)).isEqualTo(status);
            assertThat(id("SELECT COUNT(*) FROM audit_log WHERE biz_type='receiving_order' AND biz_id=? AND operation_type=? AND operator_name=?",order,status.equals("approved")?"approve":"reject",code+"A")).isOne();
        }
    }

    @Test @Order(1) void approverReadsAndApprovesExactlyOnce() throws Exception {
        var no=create();
        assertThat(ok("GET",base+"?receivingNo="+no,approver,null).path("rows").get(0).path("receivingNo").asText()).isEqualTo(no);
        assertThat(ok("GET",base+"/"+no,approver,null).toString()).contains(no);
        var endpoint=base+"/"+no+"/approve";
        assertThat(ok("PUT",endpoint,approver,Map.of("opinion","验收通过")).path("status").asText()).isEqualTo("approved");
        request("PUT",endpoint,approver,Map.of(),400);
        verify(no,"approved",7);
        System.out.println("APPROVE "+no+" HTTP confirmed; repeat rejected, stock=7 once");
    }
    @Test @Order(1) void desktopAndHandsetRaceAtSameApprovalEndpoint() throws Exception {
        var no=create();
        String endpoint="http://127.0.0.1:"+port+"/api"+base+"/"+no+"/approve";
        var barrier=new java.util.concurrent.CyclicBarrier(2);
        var pool=java.util.concurrent.Executors.newFixedThreadPool(2);
        try {
            var results=new java.util.ArrayList<java.util.concurrent.Future<Integer>>();
            for(String agent:java.util.List.of("Mozilla/5.0 (Windows NT 10.0)", "Mozilla/5.0 (Linux; Android 14) Mobile")) {
                results.add(pool.submit(()->{
                    var r=HttpRequest.newBuilder(URI.create(endpoint)).timeout(Duration.ofSeconds(15))
                            .header("User-Agent",agent).header("Authorization","Bearer "+approver)
                            .header("Content-Type","application/json").PUT(HttpRequest.BodyPublishers.ofString("{}")).build();
                    barrier.await(10,java.util.concurrent.TimeUnit.SECONDS);
                    var reply=client.send(r,HttpResponse.BodyHandlers.ofString());
                    assertThat(reply.statusCode()).isEqualTo(200);
                    return json.readTree(reply.body()).path("code").asInt(-1);
                }));
            }
            assertThat(java.util.List.of(results.get(0).get(),results.get(1).get())).containsExactlyInAnyOrder(0,400);
            verify(no,"approved",7);
        } finally {pool.shutdownNow();}
    }

    @Test @Order(2) void rejectRequiresReasonAndDoesNotStock() throws Exception {
        var no=create();
        var endpoint=base+"/"+no+"/reject";
        assertThat(request("PUT",endpoint,approver,Map.of("opinion"," "),400).path("message").asText()).contains("空格");
        assertThat(request("PUT",endpoint,approver,Map.of(),400).path("message").asText()).contains("拒收原因不能为空");
        verify(no,"draft",0);
        assertThat(ok("PUT",endpoint,approver,Map.of("opinion","隔离验收：包装异常")).path("status").asText()).isEqualTo("rejected");
        assertThat(db.queryForObject("SELECT remark FROM receiving_order WHERE receiving_no=?",String.class,no)).isEqualTo("隔离验收：包装异常");
        request("PUT",base+"/"+no+"/approve",approver,Map.of(),400);
        verify(no,"rejected",0);
        System.out.println("REJECT "+no+" HTTP confirmed; reason required; stock=0");
    }
    @Test @Order(3) void approverCannotCreateOrEditAndNonApproversCannotDecide() throws Exception {
        var no=create();
        request("POST",base,approver,form(),403);
        request("PUT",base+"/"+no,approver,form(),403);
        for(String token:List.of(warehouse,purchaser)) {
            request("PUT",base+"/"+no+"/approve",token,Map.of(),403);
            request("PUT",base+"/"+no+"/reject",token,Map.of("opinion","测试"),403);
        }
        verify(no,"draft",0);
        System.out.println("ROLE "+no+" six denied actions; unchanged draft, stock=0");
    }
    @Test @Order(4) void departmentScopeBlocksOutsideApproverBeforeDecision() throws Exception {
        // V76's ordinary receiving flow is global. Exercise a separate, stricter test configuration.
        long flow=id("SELECT flow_id FROM approval_flow WHERE feature_code='receiving-acceptance' AND node_code='receiving-approval' AND status=1 AND deleted=0");
        int original=db.queryForObject("SELECT data_scope FROM approval_flow WHERE flow_id=?",Integer.class,flow);
        try {
            db.update("UPDATE approval_flow SET data_scope=2 WHERE flow_id=?",flow);
            String no=create();
            // Document scope is checked before approval-flow validation.
            request("GET",base+"/"+no,otherDept,null,403);
            for (String action : List.of("approve","reject")) {
                request("PUT",base+"/"+no+"/"+action,otherDept,Map.of("opinion","测试"),403);
            }
            verify(no,"draft",0);
            assertThat(ok("PUT",base+"/"+no+"/approve",approver,Map.of()).path("status").asText()).isEqualTo("approved");
            verify(no,"approved",7);
            System.out.println("SCOPE "+no+" test-only department flow: outside denied both, inside approved");
        } finally { db.update("UPDATE approval_flow SET data_scope=? WHERE flow_id=?",original,flow); }
    }
    @Test @Order(5) void documentCreatorCannotSelfApproveAfterReassignment() throws Exception {
        String no=create();
        // Reassign only the synthetic maker after creation. Confirm under a new non-admin login.
        assertThat(db.update("""
            UPDATE sys_user_role ur JOIN sys_user u ON u.user_id=ur.user_id
            JOIN sys_role r ON r.role_code='approver' AND r.status=1 AND r.deleted=0
            SET ur.role_id=r.role_id WHERE u.username=?
            """,code+"M")).isOne();
        String reassigned=ok("POST","/auth/login",null,Map.of("username",code+"M","password",makerPassword)).path("token").asText();
        for(String action : List.of("approve","reject")) {
            var denied=request("PUT",base+"/"+no+"/"+action,reassigned,Map.of("opinion","测试"),400);
            assertThat(denied.path("message").asText()).contains("无权审批");
        }
        verify(no,"draft",0);
        System.out.println("SELF "+no+" maker with approver-only role denied both, unchanged draft");
    }
}
