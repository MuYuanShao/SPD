package com.hospital.spd.foundation;

import com.hospital.spd.common.ApiResponse;
import com.hospital.spd.foundation.service.EmergencyGrantService;
import org.springframework.web.bind.annotation.*;
import java.util.Map;

@RestController
@RequestMapping("/users/emergency-grants")
public class EmergencyGrantController {
    private final EmergencyGrantService service;
    public EmergencyGrantController(EmergencyGrantService service) { this.service=service; }
    @GetMapping public ApiResponse<Map<String,Object>> list() { return ApiResponse.ok(service.list()); }
    @PostMapping public ApiResponse<Map<String,Object>> apply(@RequestBody EmergencyGrantService.Request request) {
        return ApiResponse.ok(service.apply(request));
    }
    @PostMapping("/{id}/{action}") public ApiResponse<Map<String,Object>> decide(@PathVariable long id,@PathVariable String action) {
        return ApiResponse.ok(service.decide(id,action));
    }
}
