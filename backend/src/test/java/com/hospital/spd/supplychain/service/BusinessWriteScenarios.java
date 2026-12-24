package com.hospital.spd.supplychain.service;

import com.fasterxml.jackson.databind.*;
import java.util.*;
import java.time.LocalDate;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(properties={"spring.flyway.enabled=false","spring.sql.init.mode=never"})
abstract class BusinessWriteScenarios {
    @MockitoBean com.hospital.spd.integration.McpUploadJob external;
    @MockitoBean com.hospital.spd.common.SeedAccountSecurityGuard guard;
    @MockitoBean com.hospital.spd.system.service.DailyInventorySummaryJob daily;
    @MockitoBean com.hospital.spd.system.service.DailyQuotaStatisticsJob quota;
    @Autowired WebApplicationContext context;
    @Autowired JdbcTemplate db;
    @Autowired ObjectMapper json;
    MockMvc mvc;
    String token, orderNo, receiptNo;
    String marker="RB"+UUID.randomUUID().toString().replace("-","").substring(0,16);
    Map<String,Object> p,w;
    long count(String sql,Object... params){return db.queryForObject(sql,Long.class,params);}
    JsonNode call(String path,Object payload,boolean create) throws Exception {
        String uri="/api"+path;
        var req=(create?post(uri):put(uri)).contextPath("/api").servletPath(path)
            .contentType("application/json").content(json.writeValueAsBytes(payload));
        if(token!=null) req.header("Authorization","Bearer "+token);
        var response=mvc.perform(req).andReturn().getResponse();
        var node=json.readTree(response.getContentAsByteArray());
        if(response.getStatus()!=200 || node==null || node.path("code").asInt(-1)!=0)
            fail("SMOKE_ERROR "+path+" "+response.getStatus()+" "+(node==null?"":node.path("message").asText()));
        return node.path("data");
    }
    abstract void checkDatabase();
    @BeforeEach void setup() throws Exception {
        checkDatabase();
        assertTrue(count("select max(cast(version as unsigned)) from flyway_schema_history where success=1") >= 140);
        assertEquals(0, count("select count(*) from flyway_schema_history where success=0"));
        mvc=MockMvcBuilders.webAppContextSetup(context).addFilters(context.getBean("springSecurityFilterChain",jakarta.servlet.Filter.class)).build();
        token=call("/auth/login",Map.of("username",System.getenv("SPD_E2E_USERNAME"),"password",System.getenv("SPD_E2E_PASSWORD")),true).get("token").asText();
        w=db.queryForMap("""
            select w.warehouse_id wid,w.warehouse_code code,w.warehouse_name name,c.warehouse_id centerId,w.dept_id dept
            from warehouse w join warehouse c on c.campus_name=w.campus_name
            join sys_dept d on d.dept_id=w.dept_id and d.status=1 and d.deleted=0
            where w.warehouse_type like '%二级%' and c.warehouse_type like '%一级%'
            and w.status=1 and c.status=1 and w.deleted=0 and c.deleted=0 and w.receiving_enabled=1
            order by w.warehouse_id,c.warehouse_id limit 1
            """);
        p=db.queryForMap("""
            select p.product_code code,p.purchase_price price,p.unit,p.min_purchase_qty qty,s.supplier_id sid,s.supplier_name supplier
            from product p join supplier s on p.supplier_id=s.supplier_id
            where p.deleted=0 and p.status=1 and s.deleted=0 and s.status=1 and p.is_high_value=0
            and p.is_quota_managed=1 and p.purchase_price>0 and p.min_purchase_qty>0
            order by exists(select 1 from purchase_order_item i where i.product_id=p.product_id) desc,p.product_id limit 1
            """);
    }
    @Test void purchase() throws Exception {
        var line=Map.of("productCode",p.get("code"),"quantity",p.get("qty"),"unit",p.get("unit"),"estimatedUnitPrice",p.get("price"));
        orderNo=call("/purchase-orders",Map.of("supplierName",p.get("supplier"),"orderSource","manual",
            "purchaseType","regular","expectedArrivalDate",LocalDate.now().plusDays(7),"deptId",w.get("dept"),"items",List.of(line)),true).get("orderNo").asText();
        for(String action:List.of("submit","approve")){
            call("/purchase-orders/"+orderNo+"/action",Map.of("action",action,"opinion",marker),false);
            assertEquals(action.equals("submit")?"pending_approval":"approved",db.queryForObject("select order_status from purchase_order where order_no=?",String.class,orderNo));
            System.out.println("SMOKE_OK purchase "+action);
        }
    }
    @Test void returns() throws Exception {
        var line=Map.of("productCode",p.get("code"),"quantity",3,"qualifiedQuantity",3,"unqualifiedQuantity",0,
            "productionBatchNo",marker,"productionDate",LocalDate.now().minusDays(1),"expireDate",LocalDate.now().plusYears(1));
        receiptNo=call("/receiving-orders",Map.of("initialStock",true,"sourceType","temporary","supplierId",p.get("sid"),"supplierName",p.get("supplier"),
            "warehouseCode",w.get("code"),"warehouseName",w.get("name"),"receivingType","normal","remark",marker,"items",List.of(line)),true).get("receivingNo").asText();
        call("/receiving-orders/"+receiptNo+"/approve",Map.of("opinion",marker),false);
        long batch=count("select b.batch_id from inventory_batch b join receiving_order r using(receiving_order_id) where r.receiving_no=? and b.production_batch_no=? and r.receiving_status='approved'",receiptNo,marker);
        long balance=count("select balance_id from inventory_balance where batch_id=? and warehouse_id=? and available_qty=3",batch,w.get("wid"));
        assertEquals(1, count("select initial_stock from inventory_batch where batch_id=?", batch));
        System.out.println("SMOKE_OK receipt approved");
        for(String action:List.of("cancel","warehouse-confirm","supplier")){
            boolean supplier=action.equals("supplier");
            long source=((Number)w.get(supplier?"centerId":"wid")).longValue();
            long id=supplier?count("select balance_id from inventory_balance where warehouse_id=? and batch_id=? and available_qty=1",source,batch):balance;
            var body=new HashMap<String,Object>();
            body.put("kind",supplier?"supplier":"department");
            body.put("sourceWarehouseId",source);
            body.put(supplier?"supplierId":"destinationWarehouseId",supplier?p.get("sid"):w.get("centerId"));
            body.put("requestKey",UUID.randomUUID().toString().replace("-",""));
            body.put("reason",marker);
            body.put("selectionType","batch");
            body.put("items",List.of(Map.of("id",id,"quantity",1)));
            var no=call("/stock-returns",body,true).get("returnNo").asText();
            assertEquals(no,call("/stock-returns",body,true).get("returnNo").asText());
            if(supplier){
                assertEquals("pending_handoff",db.queryForObject("select status from stock_return_order where return_no=?",String.class,no));
                assertEquals(1,count("select locked_qty from inventory_balance where balance_id=?",id));
                String scan=db.queryForObject("select system_batch_no from inventory_batch where batch_id=?",String.class,batch);
                var payload=Map.<String,Object>of("scans",List.of(Map.of("code",scan,"quantity",1)));
                for(int attempt=0;attempt<2;attempt++)
                    assertEquals("confirmed",call("/stock-returns/"+no+"/handoff",payload,false).path("status").asText());
            } else {
                assertEquals(1,count("select locked_qty from inventory_balance where balance_id=?",id));
                String path="/stock-returns/"+no+"/"+action;
                call(path,Map.of(),false);
                if (action.equals("cancel")) {
                    var repeat=mvc.perform(put("/api"+path).contextPath("/api").servletPath(path)
                            .header("Authorization","Bearer "+token).contentType("application/json").content("{}"))
                            .andReturn().getResponse();
                    var error=json.readTree(repeat.getContentAsByteArray());
                    assertEquals(400,error.path("code").asInt());
                    assertEquals("退库单已处理",error.path("message").asText());
                } else {
                    assertEquals("confirmed",call(path,Map.of(),false).path("status").asText());
                }
            }
            assertEquals(action.equals("cancel")?"cancelled":"confirmed",db.queryForObject("select status from stock_return_order where return_no=?",String.class,no));
            assertEquals(supplier?2:3,count("select sum(available_qty) from inventory_balance where batch_id=?",batch));
            assertEquals(0,count("select sum(locked_qty) from inventory_balance where batch_id=?",batch));
            boolean cancelled=action.equals("cancel");
            String available="select coalesce(sum(available_qty),0) from inventory_balance where batch_id=? and warehouse_id=?";
            assertEquals(cancelled ? 3 : 2,count(available,batch,w.get("wid")));
            assertEquals(action.equals("warehouse-confirm") ? 1 : 0,count(available,batch,w.get("centerId")));
            String movement="select count(*) from inventory_event where batch_id=? and warehouse_id=? and event_type=? and qty_change=?";
            assertEquals(cancelled ? 0 : 1,count(movement,batch,w.get("wid"),"warehouse_transfer_out",-1));
            assertEquals(cancelled ? 0 : 1,count(movement,batch,w.get("centerId"),"warehouse_transfer_in",1));
            assertEquals(supplier ? 1 : 0,count(movement,batch,w.get("centerId"),"supplier_return_out",-1));
            System.out.println("SMOKE_OK return "+action+" replay");
        }
        assertEquals(1,count("select count(*) from inventory_event where batch_id=? and event_type='supplier_return_out'",batch));
    }
}
