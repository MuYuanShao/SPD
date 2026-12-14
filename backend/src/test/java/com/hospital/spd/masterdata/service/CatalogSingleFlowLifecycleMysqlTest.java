package com.hospital.spd.masterdata.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.hospital.spd.common.OperatorContext;
import com.hospital.spd.common.OperatorContextProvider;
import com.hospital.spd.common.service.AuditLogService;
import com.hospital.spd.common.service.DocumentNumberService;
import com.hospital.spd.masterdata.PendingProductApplicationRequest;
import com.hospital.spd.masterdata.PendingProductApprovalActionRequest;
import com.hospital.spd.system.ApprovalFlowRequest;
import com.hospital.spd.system.ApprovalFlowStepRequest;
import com.hospital.spd.system.service.ApprovalFlowGuard;
import com.hospital.spd.system.service.ApprovalFlowService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import java.sql.DriverManager;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import static org.assertj.core.api.Assertions.*;

/** Actual catalog submissions, approvals and resubmission use a private department flow and roll back together. */
@EnabledIfEnvironmentVariable(named="SPD_CATALOG_FLOW_MYSQL_TESTS", matches="true")
class CatalogSingleFlowLifecycleMysqlTest {
    private String supplier, manufacturer;
    private long reviewer;
    private final ObjectMapper mapper = new ObjectMapper().findAndRegisterModules();
    @Test void inFlightFourStepsNewThreeStepsAndResubmissionUseTheirOwnRoutes() throws Exception {
        try (var connection=DriverManager.getConnection("jdbc:mysql://127.0.0.1:3306/ISPD?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=Asia/Shanghai",System.getenv("SPD_DB_USERNAME"),System.getenv("SPD_DB_PASSWORD"))) {
            connection.setAutoCommit(false);
            try {
                var jdbc=new JdbcTemplate(new SingleConnectionDataSource(connection,true));
                String code="SF-"+UUID.randomUUID().toString().substring(0,12);
                jdbc.update("INSERT INTO sys_dept (dept_code,dept_name,status,deleted) VALUES (?,?,1,0)",code,code);
                Long dept=jdbc.queryForObject("SELECT LAST_INSERT_ID()",Long.class);
                OperatorContextProvider operator=()->new OperatorContext(1L,"system","127.0.0.1",List.of("ROLE_SYSTEM"),dept,1);
                supplier=jdbc.queryForObject("""
                        SELECT supplier_name FROM supplier WHERE status=1 AND deleted=0
                         GROUP BY supplier_name HAVING COUNT(*)=1 ORDER BY supplier_name LIMIT 1
                        """,String.class);
                manufacturer=jdbc.queryForObject("""
                        SELECT manufacturer_name FROM manufacturer WHERE status=1 AND deleted=0
                         GROUP BY manufacturer_name HAVING COUNT(*)=1 ORDER BY manufacturer_name LIMIT 1
                        """,String.class);
                reviewer=jdbc.queryForObject("SELECT MIN(user_id) FROM sys_user WHERE status=1 AND deleted=0 AND user_id<>1",Long.class);
                var applicant=operator.current();
                var actor=new java.util.concurrent.atomic.AtomicReference<>(applicant);
                operator=actor::get;
                var settings=new ApprovalFlowService(jdbc,operator);
                var four=List.of(step(1,"设备科"),step(2,"采购科"),step(3,"物价科"),step(4,"医保科"));
                Long flow=((Number)settings.create(flow(dept,four)).get("flowId")).longValue();
                var routes=new CatalogApprovalRouteService(jdbc,operator);
                var service=new ProductApprovalService(jdbc,operator,new ApprovalFlowGuard(jdbc,operator),new ProductCodeService(jdbc),
                        new DocumentNumberService(jdbc),routes,new AuditLogService(jdbc,operator),null,new CatalogApplicationSnapshotService(jdbc,mapper));
                var oldRequest=request(code+"-OLD");
                String oldNo=(String)service.createApplication(oldRequest).get("applicationNo");
                String returnedNo=(String)service.createApplication(request(code+"-RET")).get("applicationNo");
                Long oldId=id(jdbc,oldNo);
                assertThat(routes.configuredSteps(oldId,1)).hasSize(4);
                settings.update(flow,flow(dept,List.of(step(1,"设备科"),step(2,"采购科"),step(4,"医保科"))));
                String newNo=(String)service.createApplication(request(code+"-NEW")).get("applicationNo");
                assertThat(routes.configuredSteps(id(jdbc,newNo),1)).hasSize(3);
                assertThat(routes.configuredSteps(oldId,1)).hasSize(4);
                assertThatThrownBy(() -> service.processAction(oldNo,new PendingProductApprovalActionRequest("approve","同意")))
                        .hasMessageContaining("不允许自审");
                var approvalActor = new OperatorContext(reviewer,"reviewer","127.0.0.1",List.of("ROLE_APPROVER"),dept,1);
                actor.set(approvalActor);
                for(int order=1;order<=3;order++) service.processAction(oldNo,new PendingProductApprovalActionRequest("approve","同意"));
                assertThat(service.getDetail(oldNo).approvalStatus()).isEqualTo("pending_step_4");
                service.processAction(oldNo,new PendingProductApprovalActionRequest("approve","同意"));
                actor.set(applicant);
                assertThat(service.getDetail(oldNo).approvalStatus()).isEqualTo("approved");
                assertThat(service.getDetail(oldNo).timeline()).hasSize(6);
                actor.set(approvalActor);
                for(int order=1;order<=3;order++) service.processAction(newNo,new PendingProductApprovalActionRequest("approve","同意"));
                actor.set(applicant);
                assertThat(service.getDetail(newNo).approvalStatus()).isEqualTo("approved");
                assertThat(service.getDetail(newNo).timeline()).hasSize(5);
                actor.set(approvalActor);
                service.processAction(returnedNo,new PendingProductApprovalActionRequest("return","补充资料"));
                actor.set(applicant);
                service.resubmitApplication(returnedNo,request(code+"-RET"));
                assertThat(routes.configuredSteps(id(jdbc,returnedNo),1)).hasSize(4);
                assertThat(routes.configuredSteps(id(jdbc,returnedNo),2)).hasSize(3);
                assertThat(service.getDetail(returnedNo).approvalStatus()).isEqualTo("pending_step_1");
                assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM product WHERE product_code IN (?,?)",Integer.class,code+"-OLD",code+"-NEW")).isEqualTo(2);
                assertThatThrownBy(()->settings.create(flow(dept,four))).hasMessageContaining("已有启用");
                // Only change the synthetic flow and document within this rollback transaction.
                var manager = jdbc.queryForMap("""
                        SELECT u.user_id,u.dept_id FROM sys_user u
                        JOIN sys_dept d ON d.dept_id=u.dept_id AND d.status=1 AND d.deleted=0
                        JOIN sys_user_role ur ON u.user_id=ur.user_id
                        JOIN sys_role r ON r.role_id=ur.role_id AND r.status=1 AND r.deleted=0
                        JOIN sys_role_perm rp ON r.role_id=rp.role_id
                        JOIN sys_permission p ON rp.perm_id=p.perm_id AND p.status=1 AND p.deleted=0
                        WHERE u.status=1 AND u.deleted=0 AND u.user_id<>1
                          AND p.perm_code IN ('pending-product-catalog','pending-product-catalog:write')
                        GROUP BY u.user_id,u.dept_id HAVING COUNT(DISTINCT p.perm_code)=2 LIMIT 1
                        """);
                Long managerId = ((Number)manager.get("user_id")).longValue();
                Long managerDept = ((Number)manager.get("dept_id")).longValue();
                var managerStep = new ApprovalFlowStepRequest(null,1,"负责人","dept_manager",null,managerId,managerDept,1,false,1,1);
                settings.update(flow,flow(dept,List.of(managerStep)));
                String repairNo=(String)service.createApplication(request(code+"-FIX")).get("applicationNo");
                jdbc.update("UPDATE pending_product_approval_route_step SET user_id=NULL WHERE application_id=? AND flow_id=?",
                        id(jdbc,repairNo),flow);
                settings.update(flow,flow(dept,List.of(managerStep)));
                actor.set(new OperatorContext(1L,"testAdmin","127.0.0.1",List.of("ROLE_ADMIN"),dept,1));
                var assignments = new CatalogManagerAssignmentService(jdbc,routes,operator,new AuditLogService(jdbc,operator));
                var preview = assignments.preview(flow);
                assertThat(preview.pending()).isOne();
                assignments.apply(flow,preview.version());
                assertThat(assignments.preview(flow).pending()).isZero();
                assertThat(routes.currentStep(id(jdbc,repairNo),1).userId()).isEqualTo(managerId);
                actor.set(new OperatorContext(managerId,"testManager","127.0.0.1",List.of("ROLE_APPROVER"),managerDept,1));
                assertThat(service.processAction(repairNo,new PendingProductApprovalActionRequest("approve","同意")))
                        .containsEntry("status","approved");
                System.out.println("CATALOG FLOW VERIFIED: old 4-step completed; new 3-step completed; returned round uses latest 3-step; product rows persisted within rollback transaction");
            } finally { connection.rollback(); }
        }
    }
    private long id(JdbcTemplate jdbc,String no) { return jdbc.queryForObject("SELECT application_id FROM pending_product_application WHERE application_no=?",Long.class,no); }
    private PendingProductApplicationRequest request(String code) {
        return mapper.convertValue(Map.of("applicationType","新品准入","productCode",code,"productName",code,"specModel","6.0","unit","个","purchasePrice",1,"supplierName",supplier,"manufacturerName",manufacturer,"registrationNo",code,"registrationExpireDate","2099-12-31"),PendingProductApplicationRequest.class);
    }
    private ApprovalFlowStepRequest step(int order,String name) { return new ApprovalFlowStepRequest(null,order,name,"user",null,reviewer,null,1,false,1,1); }
    private ApprovalFlowRequest flow(Long dept,List<ApprovalFlowStepRequest> steps) {
        return new ApprovalFlowRequest("pending-product-catalog","待审批目录","initial-review","目录顺序审批","department",dept.toString(),1,1,"回滚测试",dept,steps);
    }
}
