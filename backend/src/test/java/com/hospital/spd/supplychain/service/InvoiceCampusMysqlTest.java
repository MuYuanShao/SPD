package com.hospital.spd.supplychain.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.hospital.spd.integration.McpPhase3FeedbackService;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.util.*;
import static org.assertj.core.api.Assertions.*;

@SpringBootTest(properties={"SPD_MCP_ENABLED=true","SPD_MCP_UPLOAD_ENABLED=false","SPD_MCP_ORGANIZATION=invoice-test"})
@EnabledIfEnvironmentVariable(named="SPD_MYSQL_INTEGRATION_TESTS", matches="true")
class InvoiceCampusMysqlTest {
    static IsolatedMysqlDatabase database;
    @DynamicPropertySource static void register(DynamicPropertyRegistry registry) {
        database=new IsolatedMysqlDatabase();
        database.register(registry);
    }
    @AfterAll static void close() { if (database!=null) database.close(); }
    @Autowired JdbcTemplate db;
    @Autowired InvoiceService invoices;
    @Autowired McpPhase3FeedbackService feedback;
    String code;
    long supplier, bill;

    private long insert(String sql,Object... args) {
        var keys = new org.springframework.jdbc.support.GeneratedKeyHolder();
        db.update(connection -> {
            var statement=connection.prepareStatement(sql,java.sql.Statement.RETURN_GENERATED_KEYS);
            for (int i=0;i<args.length;i++) statement.setObject(i+1,args[i]);
            return statement;
        },keys);
        return Objects.requireNonNull(keys.getKey()).longValue();
    }

    @BeforeEach void data() {
        assertThat(db.queryForObject("SELECT DATABASE()",String.class)).matches("spd_test_[0-9a-f]{32}");
        code=UUID.randomUUID().toString().replace("-","");
        supplier=insert("INSERT INTO supplier(supplier_code,supplier_name,credit_code,supplier_type,contact_name,contact_phone,approval_status,status) VALUES (?,?,?,'配送商','测试','00000000000','approved',1)",code,code,code.substring(0,18));
        long category=insert("INSERT INTO product_category(category_code,category_name,level) VALUES (?, ?,1)",code,code);
        long product=insert("INSERT INTO product(product_code,product_name,spec_model,category_id,unit) VALUES (?,?,'常规',?,'件')",code,code,category);
        bill=insert("INSERT INTO settlement_bill(settlement_no,supplier_id,settlement_period,settlement_mode,total_amount,status) VALUES (?,?,'2026-01','purchase_in',20,'pending_confirm')",code,supplier);
        for (String campus : List.of("东","西")) {
            String key=code+campus;
            long warehouse=insert("INSERT INTO warehouse(warehouse_code,warehouse_name,warehouse_type,campus_name) VALUES (?,?,'中心库',?)",key,key,campus);
            long receipt=insert("INSERT INTO receiving_order(receiving_no,supplier_id,warehouse_id) VALUES (?,?,?)",key,supplier,warehouse);
            long batch=insert("INSERT INTO inventory_batch(system_batch_no,product_id,receiving_order_id,batch_unit_price) VALUES (?,?,?,10)",key,product,receipt);
            db.update("INSERT INTO settlement_bill_item(settlement_id,source_biz_type,source_biz_id,product_id,batch_id,quantity,unit_price,amount,goods_type) VALUES (?,'invoice_fixture',?,?,?,1,10,10,'loose')",bill,batch,product,batch);
        }
        db.update("INSERT INTO mcp_phase3_document(document_type,source_id,revision,published) VALUES ('settlement',?,1,1)",bill);
    }

    private String feedback(String type,long revision,String previous) {
        String key=UUID.randomUUID().toString();
        var payload=Map.of("settlementId",bill,"settlementRevision",revision,"supplierCode",code,
                "feedbackType",type,"confirmedAmount","20","externalOperatorId","supplier-user","withdrawsMessageId",previous);
        feedback.receive(key,new ObjectMapper().valueToTree(Map.of("messageId",key,"sourceSystem","MCP-UI",
                "schemaVersion","3.0","organization","invoice-test","payload",payload)));
        return key;
    }

    private Map<String,Object> registerInvoice(int east,int west) {
        List<Map<String,Object>> lines=new ArrayList<>();
        if (east>0) lines.add(Map.of("settlementId",bill,"campus","东","amount",east));
        if (west>0) lines.add(Map.of("settlementId",bill,"campus","西","amount",west));
        return invoices.create(Map.of("supplierId",supplier,"invoiceCode",code,"invoiceNumber",UUID.randomUUID().toString(),
                "invoiceDate",db.queryForObject("SELECT CURRENT_DATE",String.class),"amount",east+west,
                "supplierConfirmation","不可绕过","confirmationDate","2025-01-01",
                "groupingMode",east*west==0?"campus":"combined","allocations",lines));
    }

    @Test void confirmedAllocationsCannotBeReusedAcrossModes() {
        feedback("received",1,"");
        assertThatThrownBy(()->registerInvoice(6,0)).hasMessageContaining("供应商确认");
        feedback("confirmed",1,"");
        var first=registerInvoice(6,0);
        assertThatThrownBy(()->registerInvoice(5,1)).hasMessageContaining("院区");
        registerInvoice(4,10);
        assertThat(invoices.payables(supplier)).isEmpty();
        assertThat(invoices.verify(first.get("invoiceNo").toString())).containsEntry("status","verified");
        assertThat(db.queryForObject("SELECT COUNT(*) FROM invoice_settlement_allocation WHERE settlement_id=?",Long.class,bill)).isEqualTo(3L);
    }

    @Test void withdrawnAndSupersededConfirmationsDoNotAuthorizeInvoicing() {
        String message=feedback("confirmed",1,"");
        feedback("withdrawn",1,message);
        assertThatThrownBy(()->registerInvoice(1,0)).hasMessageContaining("供应商确认");
        feedback("confirmed",1,"");
        var obsolete = registerInvoice(1,0);
        db.update("UPDATE mcp_phase3_document SET revision=2 WHERE document_type='settlement' AND source_id=?",bill);
        assertThatThrownBy(()->registerInvoice(1,0)).hasMessageContaining("供应商确认");
        feedback("confirmed",2,"");
        assertThatThrownBy(()->invoices.verify(obsolete.get("invoiceNo").toString())).hasMessageContaining("确认");
        assertThat(registerInvoice(1,0)).containsEntry("status","pending_verification");
    }
}
