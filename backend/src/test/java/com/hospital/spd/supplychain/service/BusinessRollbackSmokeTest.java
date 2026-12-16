package com.hospital.spd.supplychain.service;

import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.test.context.transaction.AfterTransaction;
import org.springframework.transaction.annotation.Transactional;
import static org.junit.jupiter.api.Assertions.assertEquals;

@EnabledIfEnvironmentVariable(named="SPD_ROLLBACK_SMOKE", matches="ISPD_V132")
@Transactional(timeout=25)
class BusinessRollbackSmokeTest extends BusinessWriteScenarios {
    @Override void checkDatabase() {
        assertEquals("ispd_v132",db.queryForObject("select database()",String.class));
        assertEquals(0,count("select @@autocommit"));
    }
    @AfterTransaction void checkRollback(){
        assertEquals(0,count("select count(*) from inventory_batch where production_batch_no=?",marker));
        assertEquals(0,count("select count(*) from stock_return_order where reason=?",marker));
        if(orderNo!=null) assertEquals(0,count("select count(*) from purchase_order where order_no=?",orderNo));
        if(receiptNo!=null) assertEquals(0,count("select count(*) from receiving_order where receiving_no=?",receiptNo));
        System.out.println("SMOKE_OK rollback verified");
    }
}
