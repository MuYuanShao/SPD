package com.hospital.spd.integration;

import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import com.hospital.spd.common.service.AuditLogService;
import java.util.*;

/** Receives supplier collaboration receipts without changing settlement, payment or inventory facts. */
@Service
public class McpPhase3FeedbackService {
    private final JdbcTemplate db;private final Environment env;private final AuditLogService audit;
    public McpPhase3FeedbackService(JdbcTemplate db,Environment env,AuditLogService audit){this.db=db;this.env=env;this.audit=audit;}
    @Transactional public Map<String,Object> receive(String key,JsonNode request) {
        UUID.fromString(key);
        require(key.equals(request.path("messageId").asText()),"反馈消息编号不一致");
        require("MCP-UI".equals(request.path("sourceSystem").asText()) && "3.0".equals(request.path("schemaVersion").asText()),"反馈来源或协议不合法");
        require(!env.getProperty("SPD_MCP_ORGANIZATION","").isBlank() && env.getProperty("SPD_MCP_ORGANIZATION").equals(request.path("organization").asText()),"反馈机构不匹配");
        if ("supplier_return".equals(request.path("documentType").asText())) {
            return returnFeedback(key, request);
        }
        JsonNode payload=request.path("payload");long id=Long.parseLong(payload.path("settlementId").asText());
        long revision=Long.parseLong(payload.path("settlementRevision").asText());
        String supplier=payload.path("supplierCode").asText(),type=payload.path("feedbackType").asText();
        require(Set.of("received","disputed","withdrawn","confirmed").contains(type),"反馈类型不合法");
        require(payload.path("reason").asText().length()<=1000 && payload.path("externalOperator").asText().length()<=100,"反馈内容过长");
        require(!type.equals("disputed") || !payload.path("reason").asText().isBlank(),"差异反馈必须填写原因");
        String hash=Phase3Json.hash(request);
        var old=db.queryForList("SELECT payload_hash FROM mcp_phase3_feedback WHERE message_id=?",key);
        if(!old.isEmpty()){require(hash.equals(old.get(0).get("payload_hash")),"同一反馈编号不能用于不同内容");return Map.of("state","processed","messageId",key);}
        var document=db.queryForMap("SELECT revision FROM mcp_phase3_document WHERE document_type='settlement' AND source_id=? FOR UPDATE",id);
        require(((Number)document.get("revision")).longValue()==revision,"结算版本已变化，请刷新后反馈");
        var bills=db.queryForList("SELECT s.supplier_code FROM settlement_bill bill JOIN supplier s ON s.supplier_id=bill.supplier_id WHERE bill.settlement_id=? FOR SHARE",String.class,id);
        require(bills.size()==1 && bills.get(0).equals(supplier),"反馈结算已撤销或供应商不匹配");
        // Recheck after the document lock so concurrent retries receive the original acknowledgement.
        old=db.queryForList("SELECT payload_hash FROM mcp_phase3_feedback WHERE message_id=? FOR SHARE",key);
        if(!old.isEmpty()){require(hash.equals(old.get(0).get("payload_hash")),"同一反馈编号不能用于不同内容");return Map.of("state","processed","messageId",key);}
        if(type.equals("withdrawn")) {
            String previous=payload.path("withdrawsMessageId").asText();UUID.fromString(previous);
            var originals=db.queryForList("SELECT payload,feedback_type FROM mcp_phase3_feedback WHERE message_id=? AND settlement_id=? AND supplier_code=? FOR SHARE",previous,id,supplier);
            require(originals.size()==1 && !"withdrawn".equals(originals.get(0).get("feedback_type")),"原反馈尚未接收或不能撤回");
            JsonNode original=Phase3Json.parse(originals.get(0).get("payload").toString()).path("payload");
            require(!payload.path("externalOperatorId").asText().isBlank() && original.path("externalOperatorId").asText().equals(payload.path("externalOperatorId").asText()),"只能撤回本人反馈");
            require(db.queryForObject("SELECT COUNT(*) FROM mcp_phase3_feedback WHERE feedback_type='withdrawn' AND JSON_UNQUOTE(JSON_EXTRACT(payload,'$.payload.withdrawsMessageId'))=?",Long.class,previous)==0,"原反馈已撤回");
        }
        db.update("INSERT INTO mcp_phase3_feedback(message_id,payload_hash,settlement_id,settlement_revision,supplier_code,feedback_type,payload) VALUES(?,?,?,?,?,?,CAST(? AS JSON))",key,hash,id,revision,supplier,type,Phase3Json.json(request));
        if ("confirmed".equals(type)) {
            require(!payload.path("externalOperatorId").asText().isBlank(),"确认结算须提供供应商操作人");
            var amount = new java.math.BigDecimal(payload.path("confirmedAmount").asText());
            var gross = db.queryForObject("SELECT total_amount FROM settlement_bill WHERE settlement_id=? FOR SHARE",java.math.BigDecimal.class,id);
            require(amount.compareTo(gross)==0,"供应商确认金额与当前结算单不符");
            require(db.queryForList("SELECT message_id FROM settlement_supplier_confirmation WHERE settlement_id=? AND revision=? AND active=1 FOR UPDATE",id,revision).isEmpty(),
                    "当前结算版本已经确认");
            db.update("""
                    INSERT INTO settlement_supplier_confirmation(settlement_id,revision,message_id,confirmed_amount,confirmed_on)
                    VALUES (?,?,?,?,CURRENT_DATE)
                    ON DUPLICATE KEY UPDATE message_id=?,confirmed_amount=?,confirmed_on=CURRENT_DATE,active=1
                    """,id,revision,key,amount,key,amount);
        } else if ("disputed".equals(type) || "withdrawn".equals(type)) {
            String previous = payload.path("withdrawsMessageId").asText();
            db.update("""
                    UPDATE settlement_supplier_confirmation SET active=0
                     WHERE settlement_id=? AND (message_id=? OR (?='disputed' AND revision=?))
                    """,id,previous,type,revision);
        }
        audit.record("mcp_settlement_feedback","receive",id,key,"供应商协同反馈："+type);
        return Map.of("state","processed","messageId",key);
    }
    private Map<String,Object> returnFeedback(String key, JsonNode request) {
        require("supplier-returns".equals(env.getProperty("SPD_MCP_RETURN_ROUTE")), "退货对接未启用");
        String source = request.path("sourceId").asText();
        require(source.matches("[1-9][0-9]{0,17}"), "退货来源编号不合法");
        long id = Long.parseLong(source);
        var rows = db.queryForList("""
            SELECT r.return_no,s.supplier_code,f.stage FROM stock_return_order r
            JOIN mcp_supplier_return_flow f ON r.return_id=f.return_id
            JOIN supplier s ON r.supplier_id=s.supplier_id
            WHERE r.return_id=? AND r.return_kind='supplier' AND s.deleted=0 AND s.status=1 FOR UPDATE
            """, id);
        require(rows.size()==1 && request.path("documentNo").asText().equals(rows.get(0).get("return_no"))
                && request.path("supplierCode").asText().equals(rows.get(0).get("supplier_code")),
                "退货单号或供应商不匹配");
        String operator = request.path("operator").asText("").trim();
        require(!operator.isBlank() && operator.length()<=100, "请提供退货经办人");
        String hash = Phase3Json.hash(request);
        var ack = Map.<String,Object>of("state","processed","messageId",key);
        var prior = db.queryForList("SELECT payload_hash FROM mcp_supplier_return_action WHERE message_id=? FOR UPDATE",String.class,key);
        if (!prior.isEmpty()) {
            require(prior.get(0).equals(hash),"退货消息编号已用于不同内容");
            return ack;
        }
        String action = request.path("action").asText();
        String stage = rows.get(0).get("stage").toString();
        if ("sign".equals(action)) {
            require(Set.of("shipped","partially_signed").contains(stage),"未登记交运凭证或已完成签收");
            String shortage = request.path("reason").asText("").strip();
            require(shortage.length() <= 500,"短收说明不能超过500字");
            applySigns(id,request.path("items"));
            if (!shortage.isEmpty()) {
                require("partially_signed".equals(db.queryForObject(
                        "SELECT stage FROM mcp_supplier_return_flow WHERE return_id=?",String.class,id)),
                        "已足量签收，请核对短收说明");
            }
        } else {
            require("pending_decision".equals(stage) && Set.of("approve","reject").contains(action),
                    "退货状态已变化，请刷新后核对");
            boolean reject = "reject".equals(action);
            String reason = request.path("reason").asText("").strip();
            require(!reject || !reason.isBlank() && reason.length()<=500, "请填写不超过500字的驳回原因");
            db.update("UPDATE mcp_supplier_return_flow SET stage=?,rejection_reason=? WHERE return_id=?",
                    reject ? "rejected" : "accepted",reject ? reason : null,id);
        }
        db.update("INSERT INTO mcp_supplier_return_action(message_id,payload_hash,return_id,payload) VALUES(?,?,?,CAST(? AS JSON))",
                key,hash,id,Phase3Json.json(request));
        audit.record("mcp_supplier_return",action,id,key,"供应商退货反馈，经办人："+operator);
        return ack;
    }

    private void applySigns(long id, JsonNode items) {
        require(items.isArray() && !items.isEmpty() && items.size()<=1000,"请提供退货签收明细");
        Set<String> seen = new HashSet<>();
        for (JsonNode line : items) {
            String item = line.path("sourceLineId").asText();
            String quantity = line.path("quantity").asText();
            String previous = line.path("expectedSignedQuantity").asText();
            require(item.matches("[1-9][0-9]{0,17}") && seen.add(item)
                    && quantity.matches("[1-9][0-9]{0,17}") && previous.matches("0|[1-9][0-9]{0,17}"),
                    "请核对签收行号和数量");
            long delta = Long.parseLong(quantity);
            long expected = Long.parseLong(previous);
            var rows = db.queryForList("""
                SELECT i.quantity,COALESCE(s.signed_qty,0) signed_qty FROM stock_return_item i
                LEFT JOIN mcp_supplier_return_signed s ON i.return_id=s.return_id AND i.item_id=s.item_id
                WHERE i.return_id=? AND i.item_id=? FOR UPDATE
                """,id,Long.parseLong(item));
            require(rows.size()==1 && ((Number)rows.get(0).get("signed_qty")).longValue()==expected
                    && expected + delta <= ((Number)rows.get(0).get("quantity")).longValue(),
                    "退货明细或可签数量已变化，请刷新核对");
            db.update("""
                INSERT INTO mcp_supplier_return_signed(return_id,item_id,signed_qty) VALUES(?,?,?)
                ON DUPLICATE KEY UPDATE signed_qty=?
                """,id,Long.parseLong(item),expected+delta,expected+delta);
        }
        boolean complete = db.queryForList("""
            SELECT 1 FROM stock_return_item i LEFT JOIN mcp_supplier_return_signed s
              ON i.return_id=s.return_id AND i.item_id=s.item_id
            WHERE i.return_id=? AND COALESCE(s.signed_qty,0)<i.quantity LIMIT 1
            """,id).isEmpty();
        db.update("UPDATE mcp_supplier_return_flow SET stage=? WHERE return_id=?",
                complete ? "signed" : "partially_signed", id);
    }

    public List<Map<String,Object>> list(){return db.queryForList("SELECT message_id AS messageId,CAST(settlement_id AS CHAR) AS settlementId,CAST(settlement_revision AS CHAR) AS revision,supplier_code AS supplierCode,feedback_type AS feedbackType,payload,received_at AS receivedAt FROM mcp_phase3_feedback ORDER BY received_at DESC LIMIT 100");}
    private void require(boolean ok,String message){if(!ok)throw new IllegalArgumentException(message);}
}
