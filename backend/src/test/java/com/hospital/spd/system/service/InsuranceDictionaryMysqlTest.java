package com.hospital.spd.system.service;

import com.hospital.spd.common.OperatorContext;
import com.hospital.spd.common.service.AuditLogService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import com.hospital.spd.masterdata.service.ProductApprovalService;
import com.hospital.spd.masterdata.PendingProductApplicationRequest;
import com.hospital.spd.masterdata.PendingProductApprovalActionRequest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.flywaydb.core.Flyway;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;
import static com.hospital.spd.system.service.InsuranceWorkbookTest.*;

/** Run only on a fresh disposable loopback server with an empty spd_dictionary_test schema. */
@EnabledIfEnvironmentVariable(named="SPD_DICTIONARY_TEST_PORT",matches="[1-9][0-9]{4}")
class InsuranceDictionaryMysqlTest {
    @org.junit.jupiter.api.io.TempDir java.nio.file.Path directory;

    @Test void publicationCycle() throws Exception {
        String port = System.getenv("SPD_DICTIONARY_TEST_PORT");
        var ds = new DriverManagerDataSource("jdbc:mysql://127.0.0.1:"+port+"/spd_dictionary_test?serverTimezone=Asia/Shanghai",
                "root", System.getenv().getOrDefault("SPD_DICTIONARY_TEST_PASSWORD",""));
        var db = new JdbcTemplate(ds);
        assertThat(db.queryForList("SHOW TABLES")).isEmpty();
        Flyway.configure().dataSource(ds).load().migrate();
        var audit = mock(AuditLogService.class);
        when(audit.currentOperator()).thenReturn(OperatorContext.system());
        var service = new InsuranceDictionaryService(db,audit);
        var tx = new TransactionTemplate(new DataSourceTransactionManager(ds));
        var a = sample("001","甲");
        var b = sample("002","乙");
        var first = new MockMultipartFile("file","folder/分类.xlsx",null,workbook(a,b,a));
        var stopped = Arrays.copyOf(a,12);
        stopped[11] = "停用";
        var second = new MockMultipartFile("file",workbook(stopped));
        var bad = new MockMultipartFile("file",workbook(a,sample("001","冲突")));
        tx.executeWithoutResult(status -> {
            try {
                assertThat(service.stage(first,null,DATE)).containsEntry("id",1L);
                assertThat(db.queryForObject("SELECT source_name FROM insurance_dictionary_batch WHERE id=1",String.class))
                        .isEqualTo("分类.xlsx");
                assertThat(service.stage(first,"合成测试",DATE)).containsEntry("existing",true);
                service.activate(1,0,false,"测试全量");
                verifyProjection(db, a);
                assertThat(service.search(null,7,"","测试",1,"",null)).containsEntry("total",1L);
                assertThat(service.search(null,15,"C01","",1,"",1L)).containsEntry("total",2L);
                assertThat(service.stage(second,"连续增量",DATE)).containsEntry("id",2L);
                assertThat(service.search(2L,15,"","",1,"本批未覆盖",null)).containsEntry("total",1L);
                service.activate(2,1,false,"测试增量");
                assertThat(service.search(null,15,"","",1,"",null)).containsEntry("total",1L);
                assertThat(service.search(null,15,"",a[0],1,"",null)).containsEntry("total",0L);
                service.stage(bad,"冲突测试",DATE);
                assertThatThrownBy(() -> service.activate(3,2,false,"故意冲突")).hasMessageContaining("冲突");
                assertThat(service.batches()).containsEntry("active",2L);
                service.activate(1,2,true,"回滚测试");
                assertThat(service.search(null,15,"","",1,"",null)).containsEntry("total",2L);
                if (System.getenv("SPD_INSURANCE_SAMPLE") != null) {
                    var file = new MockMultipartFile("file",java.nio.file.Files.readAllBytes(java.nio.file.Path.of(System.getenv("SPD_INSURANCE_SAMPLE"))));
                    service.stage(file,"隔离参考",DATE);
                    var secondPage = service.search(4L,15,"","",2,"",null);
                    assertThat((List<?>)secondPage.get("rows")).hasSize(30);
                    long inherited = (long)service.search(4L,15,"","",1,"本批未覆盖",null).get("total");
                    assertThat((long)secondPage.get("total") - inherited).isEqualTo(5086L);
                    assertThatThrownBy(() -> service.activate(4,1,false,"测试")).hasMessageContaining("参考");
                }
                verifySync(db,service,audit);
                status.setRollbackOnly();
            } catch (java.io.IOException e) { throw new IllegalStateException(e); }
        });
        assertThat(service.batches()).containsEntry("active",0L);
    }
    private void verifySync(JdbcTemplate db, InsuranceDictionaryService dictionary, AuditLogService audit)
            throws java.io.IOException {
        var notices = new SystemNoticeService(db,OperatorContext::system,audit);
        var sync = new InsuranceSyncService(db,dictionary,new InsuranceDirectorySource(directory.toString()),notices,audit);
        var now = java.time.LocalDateTime.of(2026,1,2,2,0);
        assertThat(sync.run(true,now)).isNull();
        assertThat(sync.manual().outcome()).isEqualTo("无文件");
        sync.save(new InsuranceSyncService.Settings(true,"","daily","02:00",true));
        var file = directory.resolve("2025-05-20_测试.xlsx");
        java.nio.file.Files.write(file, workbook(sample("003","新增规格")));
        var result = sync.run(true,now);
        assertThat(result.outcome()).isEqualTo("待复核");
        assertThat(sync.run(true,now)).isNull();
        assertThat(sync.manual().outcome()).isEqualTo("已跳过");
        assertThat(dictionary.trial(result.batchId(),15,"","新增规格",1)).containsEntry("total",1L);
        assertThat(dictionary.search(null,15,"","新增规格",1,"",null)).containsEntry("total",0L);
        java.nio.file.Files.writeString(file,"invalid workbook");
        assertThat(sync.manual().outcome()).isEqualTo("失败");
        assertThat(dictionary.batches()).containsEntry("active",1L);
        assertThat(sync.settings(1)).containsEntry("total",4L);
        assertThat(db.queryForObject("SELECT COUNT(*) FROM system_notice WHERE title LIKE '医保耗材分类同步%' AND recipient_id IS NULL",Long.class)).isZero();
        var recipients = db.queryForList("SELECT recipient_id FROM system_notice WHERE title LIKE '医保耗材分类同步%'",Long.class);
        assertThat(recipients).isNotEmpty();
        var other = new SystemNoticeService(db, () -> new OperatorContext(99999999L,"other","",List.of(),null,1),audit);
        assertThat(other.recent()).noneMatch(n -> n.title().startsWith("医保耗材分类同步"));
    }

    private void verifyProjection(JdbcTemplate db, String[] row) {
        var fields = new HashMap<String,String>();
        for (int i=0; i<row.length; i++) fields.put(InsuranceDictionaryService.KEYS.get(i), row[i]);
        fields.put("insuranceBatch","1");
        fields.put("material","原始商品材质");
        String medical = row[0] + "000000000001";
        fields.put("medicalInsuranceCode",medical);
        var supplier = db.queryForObject("SELECT supplier_name FROM supplier WHERE status=1 AND deleted=0 GROUP BY supplier_name HAVING COUNT(*)=1 LIMIT 1",String.class);
        var manufacturer = db.queryForObject("SELECT manufacturer_name FROM manufacturer WHERE status=1 AND deleted=0 GROUP BY manufacturer_name HAVING COUNT(*)=1 LIMIT 1",String.class);
        var mapper = new com.fasterxml.jackson.databind.ObjectMapper().findAndRegisterModules();
        var input = new HashMap<String,Object>(Map.of("applicationType","新品准入","productName","分类测试耗材","specModel","A1",
                "unit","支","purchasePrice",1,"supplierName",supplier,"manufacturerName",manufacturer,
                "registrationNo","TEST-INS-001","registrationExpireDate","2099-12-31","additionalFields",Map.of("medicalInsuranceCode",medical,"material","原始商品材质")));
        var catalog = new ProductApprovalService(db);
        var no = (String)catalog.createApplication(mapper.convertValue(input,PendingProductApplicationRequest.class)).get("applicationNo");
        assertThat(catalog.getDetail(no).additionalFields()).containsAllEntriesOf(fields);
        for(int i=0; i<8 && !"approved".equals(catalog.getDetail(no).approvalStatus()); i++)
            catalog.processAction(no,new PendingProductApprovalActionRequest("approve","测试通过"));
        var approved = catalog.getDetail(no);
        assertThat(approved.approvalStatus()).isEqualTo("approved");
        assertThat(db.queryForObject("SELECT medical_insurance_code FROM product WHERE product_code=?",String.class,approved.productCode())).isEqualTo(medical);
        assertThat(catalog.sourceProduct(approved.productCode()).get("additionalFields")).isEqualTo(approved.additionalFields());
    }
}
