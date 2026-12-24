package com.hospital.spd.supplychain.service;

import com.hospital.spd.common.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.annotation.Transactional;
import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
@Transactional
@EnabledIfEnvironmentVariable(named="SPD_MYSQL_INTEGRATION_TESTS",matches="true")
class UdiPatientMysqlTest {
    static IsolatedMysqlDatabase database;
    @DynamicPropertySource static void register(DynamicPropertyRegistry registry) {
        database=new IsolatedMysqlDatabase();
        database.register(registry);
    }
    @AfterAll static void cleanup() { if (database!=null) database.close(); }
    @Autowired JdbcTemplate db;
    @Autowired RbacAuthorizationService permissions;
    private final String code=UUID.randomUUID().toString().replace("-","");
    private final String patient="fixture-"+code;
    private List<String> roles=List.of("ROLE_ADMIN");
    private UdiTraceabilityService service;

    @BeforeEach void fixture() {
        assertThat(db.queryForObject("SELECT DATABASE()",String.class)).matches("spd_test_[0-9a-f]{32}");
        long user=db.queryForObject("""
                SELECT MIN(ur.user_id) FROM sys_user_role_effective ur JOIN sys_role r ON r.role_id=ur.role_id
                 WHERE r.role_code='admin' AND r.deleted=0 AND r.status=1
                """,Long.class);
        OperatorContextProvider current=()->new OperatorContext(user,"fixture","127.0.0.1",roles,null,1);
        service=new UdiTraceabilityService(db,new DataScopeService(current),current,permissions);
        db.update("""
                INSERT INTO udi_trace_code(udi_code,unique_code,trace_scope,product_code,product_name,
                      current_location,current_status,risk_level,last_event_time,patient_no,patient_name_masked)
                VALUES (?,?,'high_value',?,'测试','科室库','patient_bound','normal',NOW(),?,'测**')
                ""","U"+code,code,code,patient);
        db.update("""
                INSERT INTO udi_trace_event(trace_code_id,event_no,event_type,event_name,biz_no,event_time,status,remark,sort_order)
                SELECT trace_code_id,?,'patient_binding','绑定患者',?,NOW(),'done',?,60
                  FROM udi_trace_code WHERE unique_code=?
                """,code,patient,patient,code);
    }

    private void verify(boolean allowed) {
        var detail=service.detail(code);
        var list=(List<?>)service.records(Map.of("keyword",code)).get("rows");
        assertThat(list).hasSize(1);
        for (var row:List.of((Map<?,?>)list.get(0),(Map<?,?>)detail.get("record"))) {
            assertThat(row.get("uniqueCode")).isEqualTo(code);
            assertThat(row.get("patientNo")).isEqualTo(allowed?patient:null);
            assertThat(row.get("patientNameMasked")).isEqualTo(allowed?"测**":null);
        }
        var event=(Map<?,?>)((List<?>)detail.get("timeline")).get(0);
        assertThat(event.get("bizNo")).isEqualTo(allowed?patient:null);
        assertThat(event.get("remark")).isEqualTo(allowed?patient:null);
    }

    @Test void independentPermissionAndSupplierVetoApplyToListDetailAndBindingHistory() {
        verify(true);
        roles=List.of("ROLE_ADMIN","ROLE_SUPPLIER");
        verify(false);
        roles=List.of("ROLE_ADMIN","supplier");
        verify(false);
        roles=List.of("ROLE_ADMIN");
        db.update("UPDATE sys_permission SET status=0 WHERE perm_code='udi-traceability:patient'");
        verify(false);
    }
}
