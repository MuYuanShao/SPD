package com.hospital.spd.supplychain;

import com.hospital.spd.common.ApiResponse;
import com.hospital.spd.supplychain.service.SurgeryService;
import org.springframework.web.bind.annotation.*;
import java.util.Map;

@RestController
@RequestMapping("/surgery")
public class SurgeryController {
    private final SurgeryService service;
    public SurgeryController(SurgeryService service) { this.service=service; }

    @GetMapping
    public ApiResponse<Map<String,Object>> list(@RequestParam(required=false) Long admissionId,
                                               @RequestParam(defaultValue="") String surgeryNo) {
        return ApiResponse.ok(service.list(admissionId,surgeryNo));
    }

    @PostMapping("/{action}")
    public ApiResponse<Long> act(@PathVariable String action,@RequestBody SurgeryService.Request request) {
        return ApiResponse.ok(service.act(action,request));
    }
}
