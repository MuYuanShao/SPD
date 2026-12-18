package com.hospital.spd.supplychain.service;

import org.junit.jupiter.api.Test;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.test.context.transaction.AfterTransaction;
import org.springframework.transaction.annotation.Transactional;
import static org.junit.jupiter.api.Assertions.assertEquals;

@EnabledIfEnvironmentVariable(named="SPD_ROLLBACK_SMOKE", matches="ispd_rollbackcheck")
@Transactional(timeout=25)
class BusinessRollbackSmokeTest extends BusinessWriteScenarios {
    // Declare the test methods here so Spring resolves the transaction on the rollback subclass.
    @Test @Override void purchase() throws Exception { super.purchase(); }
    @Test @Override void returns() throws Exception { super.returns(); }

    @DynamicPropertySource static void isolated(DynamicPropertyRegistry props) {
        props.add("spring.datasource.url", () -> "jdbc:mysql://127.0.0.1:34317/ispd_rollbackcheck?serverTimezone=Asia/Shanghai&allowPublicKeyRetrieval=true&useSSL=false");
        props.add("spring.datasource.username", () -> System.getenv("SPD_DB_USERNAME"));
        props.add("spring.datasource.password", () -> System.getenv("SPD_DB_PASSWORD"));
    }
    @Override int expectedVersion() { return 140; }

    @Override void checkDatabase() {
        assertEquals(34317, count("select @@port"));
        assertEquals("ispd_rollbackcheck",db.queryForObject("select database()",String.class));
        assertEquals(0,count("select @@autocommit"));
        // The V133 seed disables direct receipt at the department warehouse.
        // Prepare it only inside this test's rollback transaction.
        db.update("""
                UPDATE warehouse SET receiving_enabled=1
                WHERE warehouse_code='WH-ORTH' AND warehouse_type LIKE '%二级%'
                  AND status=1 AND deleted=0 AND receiving_enabled=0
                """);
    }
    @AfterTransaction void checkRollback(){
        assertEquals(0,count("select count(*) from inventory_batch where production_batch_no=?",marker));
        assertEquals(0,count("select count(*) from stock_return_order where reason=?",marker));
        if(orderNo!=null) assertEquals(0,count("select count(*) from purchase_order where order_no=?",orderNo));
        if(receiptNo!=null) assertEquals(0,count("select count(*) from receiving_order where receiving_no=?",receiptNo));
        System.out.println("SMOKE_OK rollback verified");
    }
}
