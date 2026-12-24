package com.hospital.spd.supplychain.service;

import com.hospital.spd.common.service.AuditLogService;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PreDestroy;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;

@Service
public class DeliveryOcrService {
    private final JdbcTemplate db;
    private final AuditLogService audit;
    private final ObjectMapper json;
    private final ExecutorService worker=Executors.newSingleThreadExecutor(r->{
        Thread t=new Thread(r,"delivery-ocr"); t.setDaemon(true); return t;
    });
    private final AtomicBoolean busy=new AtomicBoolean();

    public DeliveryOcrService(JdbcTemplate db, AuditLogService audit,ObjectMapper json){
        this.db=db; this.audit=audit; this.json=json;
    }
    @PreDestroy public void close(){worker.shutdownNow();}
    private long owner(){return audit.currentOperator().userId();}
    public List<Map<String,Object>> recent(){
        return db.queryForList("SELECT id,state,created_at FROM delivery_ocr WHERE operator_id=? ORDER BY id DESC LIMIT 50",owner());
    }
    @Transactional
    public long upload(byte[] bytes){
        if(bytes.length<12 || bytes.length>8388608) throw new IllegalArgumentException("请选择8MB以内的图片或PDF");
        String prefix=HexFormat.of().formatHex(bytes,0,8);
        String mime=prefix.startsWith("255044462d")?"application/pdf":prefix.startsWith("89504e470d0a1a0a")?
                "image/png":prefix.startsWith("ffd8ff")?"image/jpeg":null;
        if(mime==null) throw new IllegalArgumentException("仅支持 JPEG、PNG 或 PDF");
        db.update("INSERT INTO delivery_ocr(operator_id,mime,original) VALUES (?,?,?)",owner(),mime,bytes);
        long id=db.queryForObject("SELECT LAST_INSERT_ID()",Long.class);
        audit.record("delivery_ocr","upload",id,mime,"上传配送原件");
        return id;
    }
    public Map<String,Object> read(long id){
        var rows=db.queryForList("""
              SELECT id,state,mime,IF(state='ready',original,NULL) original,pages FROM delivery_ocr
               WHERE id=? AND operator_id=?
              """,id,owner());
        if(rows.isEmpty())throw new IllegalArgumentException("未找到本人上传的原件");
        var row=rows.get(0);
        row.put("reviews",db.queryForList("SELECT page_no,product_code,source_line,CAST(confirmed_values AS CHAR) AS fields FROM delivery_ocr_review WHERE document_id=? ORDER BY id DESC LIMIT 100",id));
        return row;
    }
    public record Review(int page,String product,String source,String productionBatchNo,String udiCode,
                         LocalDate productionDate,LocalDate expireDate,Integer quantity){}
    @Transactional
    public void confirm(long id,Review r){
        var pages=db.queryForList("SELECT pages FROM delivery_ocr WHERE id=? AND operator_id=? AND state='ready'",String.class,id,owner());
        if(pages.isEmpty() || r.page<1 || r.page>pages.get(0).split("\f",-1).length
                || r.product==null || r.product.isBlank() || r.product.length()>100
                || r.source==null || r.source.length()>500
                || r.productionBatchNo==null || r.productionBatchNo.length()>100
                || r.udiCode==null || r.udiCode.length()>255 || (r.quantity!=null && r.quantity<1)
                || (r.productionDate!=null && r.expireDate!=null && r.productionDate.isAfter(r.expireDate)))
            throw new IllegalArgumentException("请核对原件页码、耗材、日期及数量");
        if(!r.source.isBlank() && !pages.get(0).split("\f",-1)[r.page-1].contains(r.source))
            throw new IllegalArgumentException("原文与当前页不一致");
        try {
            db.update("INSERT INTO delivery_ocr_review(document_id,page_no,product_code,source_line,confirmed_values) VALUES (?,?,?,?,?)",
                    id,r.page,r.product,r.source,json.writeValueAsString(r));
        }catch(IOException e){throw new IllegalStateException("无法记录确认内容",e);}
        audit.record("delivery_ocr","confirm",id,r.product,"人工核对第"+r.page+"页，填入草稿");
    }

    @Scheduled(fixedDelay=3000,initialDelay=5000)
    public void dispatch(){
        if(busy.compareAndSet(false,true))worker.submit(()->{
            try { processNext(); }
            catch(RuntimeException ex){org.slf4j.LoggerFactory.getLogger(getClass()).warn("读取识别队列失败 {}",ex.getClass().getSimpleName());}
            finally{busy.set(false);}
        });
    }
    public void processNext(){
        db.update("UPDATE delivery_ocr SET state='failed' WHERE state='running' AND started_at<NOW()-INTERVAL 5 MINUTE");
        var ids=db.queryForList("SELECT id FROM delivery_ocr WHERE state='queued' ORDER BY id LIMIT 1",Long.class);
        if(ids.isEmpty())return;
        long id=ids.get(0);
        if(db.update("UPDATE delivery_ocr SET state='running',started_at=NOW(6) WHERE id=? AND state='queued'",id)!=1)return;
        try{
            var data=db.queryForObject("SELECT original FROM delivery_ocr WHERE id=?",byte[].class,id);
            String pages=recognize(data);
            db.update("UPDATE delivery_ocr SET state='ready',pages=? WHERE id=? AND state='running'",pages,id);
        }catch(Exception e){
            db.update("UPDATE delivery_ocr SET state='failed' WHERE id=?",id);
            if(e instanceof InterruptedException)Thread.currentThread().interrupt();
            org.slf4j.LoggerFactory.getLogger(getClass()).warn("本地识别失败 #{} {}",id,e.getClass().getSimpleName());
        }
    }
    static String recognize(byte[] bytes) throws IOException,InterruptedException {
        String script;
        try(var resource=DeliveryOcrService.class.getResourceAsStream("/delivery-ocr.ps1")){
            script=new String(Objects.requireNonNull(resource).readAllBytes(),StandardCharsets.UTF_8);
        }
        var child=new ProcessBuilder("powershell.exe","-NoProfile","-NonInteractive","-Command",script)
                .redirectError(ProcessBuilder.Redirect.DISCARD).start();
        try {
            var output=CompletableFuture.supplyAsync(()->{
                try(var reader=child.inputReader(StandardCharsets.US_ASCII)){
                    return reader.lines().map(line->new String(Base64.getDecoder().decode(line),StandardCharsets.UTF_8)).toList();
                }catch(IOException e){throw new UncheckedIOException(e);}
            });
            try(var stream=child.getOutputStream()){
                stream.write(Base64.getEncoder().encode(bytes));
                stream.write('\n');
            }
            if(!child.waitFor(120,TimeUnit.SECONDS)||child.exitValue()!=0)throw new IOException("本地识别未完成");
            var lines=output.join();
            if(lines.isEmpty() || lines.size()>20)throw new IOException("识别页数异常");
            return String.join("\f",lines);
        }finally{if(child.isAlive())child.destroyForcibly();}
    }
}
