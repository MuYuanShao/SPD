package com.hospital.spd.supplychain;

import com.hospital.spd.common.ApiResponse;
import com.hospital.spd.supplychain.service.InstitutionTransferService;
import org.springframework.web.bind.annotation.*;
import java.util.Map;

@RestController
@RequestMapping("/master-data/warehouses/institution-transfers")
public class InstitutionTransferController {
    private final InstitutionTransferService service;
    public InstitutionTransferController(InstitutionTransferService service) { this.service=service; }
    @GetMapping public ApiResponse<Map<String,Object>> list() { return ApiResponse.ok(service.options()); }
    @PutMapping("/campuses/{id}")
    public ApiResponse<Boolean> assign(@PathVariable long id,@RequestBody Map<String,String> body) {
        service.assign(id,body.get("code"));
        return ApiResponse.ok(true);
    }
    @PostMapping("/terms")
    public ApiResponse<Boolean> terms(@RequestBody InstitutionTransferService.Terms body) {
        service.publish(body);
        return ApiResponse.ok(true);
    }
    @PostMapping public ApiResponse<Long> authorize(@RequestBody InstitutionTransferService.Request request) {
        return ApiResponse.ok(service.authorize(request));
    }
    @PutMapping("/{id}/{action}")
    public ApiResponse<Boolean> act(@PathVariable long id,@PathVariable String action) {
        service.act(id,action);
        return ApiResponse.ok(true);
    }
}
