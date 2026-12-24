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
class DeliveryOcrMysqlTest {
    static IsolatedMysqlDatabase database;
    @DynamicPropertySource static void register(DynamicPropertyRegistry registry) {
        database=new IsolatedMysqlDatabase();
        database.register(registry);
    }
    @AfterAll static void cleanup() { if (database!=null) database.close(); }
    @AfterEach void reset() { RequestContextHolder.resetRequestAttributes(); }

    @Autowired DeliveryOcrService service;
    @Autowired JdbcTemplate db;

    private void actor(long id) {
        var request=new MockHttpServletRequest();
        request.setAttribute("currentUserId",id);
        request.setAttribute("currentUsername","fixture");
        request.setAttribute("currentRoles",List.of("ROLE_ADMIN"));
        request.setAttribute("currentDataScope",1);
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
    }


    @Test void reviewIsPersonalAndDoesNotCreateReceipt(){
        actor(1);
        long id=service.upload("%PDF-example".getBytes());
        var review=new DeliveryOcrService.Review(2,"P-01","LOT: B54321","B54321","",null,null,3);
        assertThatThrownBy(()->service.confirm(id,review)).isInstanceOf(IllegalArgumentException.class);
        db.update("UPDATE delivery_ocr SET state='ready',pages=? WHERE id=?","first\fLOT: B54321",id);
        actor(2);
        assertThatThrownBy(()->service.read(id)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(()->service.confirm(id,review)).isInstanceOf(IllegalArgumentException.class);
        actor(1);
        long before=db.queryForObject("SELECT COUNT(*) FROM inventory_event",Long.class);
        service.confirm(id,review);
        assertThat((List<?>)service.read(id).get("reviews")).hasSize(1);
        assertThat(db.queryForObject("SELECT COUNT(*) FROM inventory_event",Long.class)).isEqualTo(before);
    }
    @Test @EnabledIfEnvironmentVariable(named="SPD_OCR_FIXTURES",matches=".+")
    void recognizesActualDocuments() throws Exception{
        actor(1);
        var root=java.nio.file.Path.of(System.getenv("SPD_OCR_FIXTURES"));
        for(String path:List.of("ocr.png","ocr.pdf")){
            byte[] original=java.nio.file.Files.readAllBytes(root.resolve(path));
            long key=service.upload(original);
            assertThat(service.read(key)).containsEntry("state","queued");
            service.processNext();
            var document=service.read(key);
            assertThat(document).containsEntry("state","ready");
            assertThat((byte[])document.get("original")).isEqualTo(original);
            var text=(String)document.get("pages");
            assertThat(text).contains("A12345");
            if(path.endsWith("pdf")){
                assertThat(text.split("\f")).hasSize(2);
                assertThat(text.split("\f")[1]).contains("B54321");
            }
        }
    }
}
