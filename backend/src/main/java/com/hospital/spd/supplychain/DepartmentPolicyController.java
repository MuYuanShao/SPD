package com.hospital.spd.supplychain;

import com.hospital.spd.common.ApiResponse;
import com.hospital.spd.supplychain.service.DepartmentPolicyService;
import com.hospital.spd.supplychain.service.OperationalDeliveryModule;
import org.springframework.web.bind.annotation.*;
import java.math.BigDecimal;
import java.util.*;

@RestController
@RequestMapping("/operational-closure")
public class DepartmentPolicyController {
    private final DepartmentPolicyService policy;
    private final OperationalDeliveryModule deliveries;
    public DepartmentPolicyController(DepartmentPolicyService policy,OperationalDeliveryModule deliveries) {
        this.policy=policy;
        this.deliveries=deliveries;
    }
    @GetMapping("/department-policy")
    public ApiResponse<Map<String,Object>> options() { return ApiResponse.ok(policy.options()); }
    @PostMapping("/department-policy")
    public ApiResponse<Map<String,Object>> save(@RequestBody DepartmentPolicyService.Rule rule) {
        return ApiResponse.ok(policy.save(rule));
    }
    @GetMapping("/picking-timeouts")
    public ApiResponse<List<Map<String,Object>>> timeouts() { return ApiResponse.ok(deliveries.pickingTimeouts()); }
    public record Cancel(String deliveryNo,String scanned,BigDecimal quantity,String reason) {}
    @PostMapping("/picking-cancel")
    public ApiResponse<Map<String,Object>> cancel(@RequestBody Cancel request) {
        return ApiResponse.ok(deliveries.cancelPick(request.deliveryNo(),request.scanned(),request.quantity(),request.reason()));
    }
    public record Release(String deliveryNo,String scanned,BigDecimal quantity) {}
    @PostMapping("/picking-timeouts")
    public ApiResponse<Map<String,Object>> release(@RequestBody Release request) {
        return ApiResponse.ok(deliveries.releaseTimeout(request.deliveryNo(),request.scanned(),request.quantity()));
    }
}
