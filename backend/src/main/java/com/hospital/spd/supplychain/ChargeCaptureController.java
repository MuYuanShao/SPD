package com.hospital.spd.supplychain;

import com.hospital.spd.common.ApiResponse;
import com.hospital.spd.supplychain.service.ChargeCaptureService;
import org.springframework.web.bind.annotation.*;
import java.util.*;

@RestController
@RequestMapping("/operational-closure/high-value/captures")
public class ChargeCaptureController {
    private final ChargeCaptureService service;
    public ChargeCaptureController(ChargeCaptureService service) { this.service=service; }

    @GetMapping
    public ApiResponse<List<Map<String,Object>>> pending() { return ApiResponse.ok(service.pending()); }

    @GetMapping("/internal")
    public ApiResponse<Boolean> internalEnabled() { return ApiResponse.ok(service.internalEnabled()); }

    @PostMapping("/internal")
    public ApiResponse<Map<String,Object>> charge(@RequestBody ChargeCaptureService.Input input) {
        return ApiResponse.ok(service.charge(input));
    }

    @PostMapping
    public ApiResponse<Map<String,Object>> save(@RequestBody ChargeCaptureService.Input input) {
        return ApiResponse.ok(service.save(input));
    }
}
