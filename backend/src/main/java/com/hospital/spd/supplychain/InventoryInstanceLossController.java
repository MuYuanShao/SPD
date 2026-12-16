package com.hospital.spd.supplychain;

import com.hospital.spd.common.ApiResponse;
import com.hospital.spd.supplychain.service.InventoryInstanceLossService;
import org.springframework.web.bind.annotation.*;
import java.util.Map;

@RestController
@RequestMapping("/inventory/stocktaking/instances")
public class InventoryInstanceLossController {
    private final InventoryInstanceLossService service;

    public InventoryInstanceLossController(InventoryInstanceLossService service) {
        this.service = service;
    }

    @PostMapping("/loss")
    public ApiResponse<Map<String,Object>> confirm(@RequestBody InventoryInstanceLossService.Request request) {
        return ApiResponse.ok(service.confirm(request));
    }
}
