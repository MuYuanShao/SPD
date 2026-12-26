package com.hospital.spd.system;

import com.hospital.spd.common.ApiResponse;
import com.hospital.spd.system.service.SystemConfigService;
import com.hospital.spd.system.service.SystemConfigReviewService;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

/**
 * Exposes CRUD and status endpoints for scoped system configuration rows.
 */
@RestController
@RequestMapping("/system-config")
public class SystemConfigController {
    private final SystemConfigService systemConfigService;

    private final SystemConfigReviewService reviews;

    public SystemConfigController(SystemConfigService systemConfigService,SystemConfigReviewService reviews) {
        this.reviews=reviews;
        this.systemConfigService = systemConfigService;
    }

    @GetMapping
    public ApiResponse<List<SystemConfigRow>> list(@RequestParam(required = false) String configType,
                                                   @RequestParam(required = false) String keyword,
                                                   @RequestParam(required = false) String status) {
        return ApiResponse.ok(systemConfigService.list(configType, keyword, status));
    }

    @PostMapping
    public ApiResponse<Map<String, Object>> create(@RequestBody SystemConfigRequest request) {
        return ApiResponse.ok(reviews.submit(null,request,null));
    }

    @PutMapping("/{configId}")
    public ApiResponse<Map<String, Object>> update(@PathVariable Long configId,
                                                   @RequestBody SystemConfigRequest request) {
        return ApiResponse.ok(reviews.submit(configId,request,null));
    }

    @PutMapping("/{configId}/status")
    public ApiResponse<Map<String, Object>> updateStatus(@PathVariable Long configId,
                                                         @RequestBody Map<String, Integer> request) {
        return ApiResponse.ok(reviews.submit(configId,null,request.get("status")));
    }

    @PostMapping("/preview")
    public ApiResponse<?> preview(@RequestParam(required=false) Long configId,@RequestBody SystemConfigRequest request) {
        return ApiResponse.ok(reviews.preview(configId,request));
    }

    @GetMapping("/schedules")
    public ApiResponse<?> schedules() {
        return ApiResponse.ok(reviews.schedules());
    }

    @GetMapping("/reviews")
    public ApiResponse<List<Map<String,Object>>> pending() {
        return ApiResponse.ok(reviews.pending());
    }

    @PostMapping("/reviews/{id}")
    public ApiResponse<Boolean> decide(@PathVariable long id,@RequestParam boolean approve) {
        reviews.decide(id,approve);
        return ApiResponse.ok(true);
    }
}
