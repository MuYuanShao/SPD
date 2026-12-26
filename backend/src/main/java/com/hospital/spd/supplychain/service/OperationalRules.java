package com.hospital.spd.supplychain.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import java.util.*;

final class OperationalRules {
    private static final ObjectMapper JSON = new ObjectMapper();
    private final JdbcTemplate db;
    OperationalRules(JdbcTemplate db) { this.db=db; }

    private JsonNode read(String key) {
        var values=db.queryForList("""
                SELECT config_value FROM system_config
                 WHERE config_type='parameter' AND scope_type='global' AND scope_id='default'
                   AND config_key=? AND status=1 AND deleted=0 AND effective_time<=NOW()
                   AND (expire_time IS NULL OR expire_time>NOW()) FOR SHARE
                """,String.class,key);
        if(values.isEmpty()) return null;
        try {
            var node=JSON.readTree(values.get(0));
            if(node.isTextual()) node=JSON.readTree(node.asText());
            if(node.isArray() || node.isObject()) return node;
        } catch(Exception ignored) { }
        throw new IllegalArgumentException("请核对系统参数 "+key);
    }

    void checkOwner(Object reason,Object owner) {
        JsonNode rules=read("stock.loss_owners");
        if(rules==null) return;
        if(!rules.isObject()) throw new IllegalArgumentException("盘亏原因规则应为对象");
        JsonNode owners=rules.get(Objects.toString(reason,"").trim());
        if(owners==null) owners=rules.get("*");
        if(owners==null) return;
        if(owners.isArray()) for(JsonNode allowed:owners) if(allowed.asText().equals(owner)) return;
        throw new IllegalArgumentException("该盘亏原因不允许所选责任方");
    }

    void guardBill(Object id) {
        var kinds=db.queryForList("""
                SELECT k.kind FROM settlement_bill_item i
                  JOIN high_value_charge h ON i.source_biz_type='high_value_charge' AND h.charge_id=i.source_biz_id
                  JOIN billing_conflict_kind k ON k.charge_no=h.charge_no
                 WHERE i.settlement_id=? AND k.occurrences>k.reviewed_count FOR SHARE
                """,String.class,id);
        var lowKinds=db.queryForList("""
                SELECT k.kind FROM settlement_bill_item i
                  JOIN low_value_binding_line l ON i.source_biz_type='department_consumption_item'
                     AND l.consumption_item_id=i.source_biz_id
                  JOIN low_value_billing_conflict k ON k.charge_detail_id=l.charge_detail_id
                 WHERE i.settlement_id=? AND k.occurrences>k.reviewed_count FOR SHARE
                """,String.class,id);
        if(kinds.isEmpty() && lowKinds.isEmpty()) return;
        var blocked=read("billing.block_conflicts");
        if(blocked==null) return;
        if(!blocked.isArray()) throw new IllegalArgumentException("计费异常拦截规则应为数组");
        for(var kind:blocked) if(kinds.contains(kind.asText()) || lowKinds.contains(kind.asText()) || "*".equals(kind.asText()))
            throw new IllegalArgumentException("本单涉及计费差异，暂不可确认，请先核对计费流水");
    }

    String freeze(Map<String,Object> body) {
        var rules=read("quality.freeze_rules");
        if(rules==null || rules.isEmpty()) return "manual";
        String key=Objects.toString(body.get("qualityType"),"").trim()+"/"+Objects.toString(body.get("qualityLevel"),"").trim();
        String mode=rules.path(key).asText();
        if(!List.of("hospital","batch","quantity","unit").contains(mode))
            throw new IllegalArgumentException("质量异常类型与等级未匹配冻结规则");
        return mode;
    }
}
