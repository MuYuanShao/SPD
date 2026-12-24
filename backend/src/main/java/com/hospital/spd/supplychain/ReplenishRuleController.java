package com.hospital.spd.supplychain;

import com.hospital.spd.common.ApiResponse;
import com.hospital.spd.supplychain.service.ReplenishRuleService;
import org.springframework.web.bind.annotation.*;
import java.util.*;

@RestController
@RequestMapping("/operational-closure")
public class ReplenishRuleController {
    private final ReplenishRuleService rules;
    public ReplenishRuleController(ReplenishRuleService rules){ this.rules=rules; }
    @GetMapping("/department-policy/replenish")
    public ApiResponse<List<Map<String,Object>>> list(){ return ApiResponse.ok(rules.list()); }
    @PostMapping("/department-policy/replenish")
    public ApiResponse<List<Map<String,Object>>> save(@RequestBody ReplenishRuleService.Rule rule){ return ApiResponse.ok(rules.save(rule)); }
    public record Confirmation(String taskNo) {}
    @PostMapping("/shortage/confirm")
    public ApiResponse<Boolean> confirm(@RequestBody Confirmation request){rules.confirm(request.taskNo());return ApiResponse.ok(true);}
}
