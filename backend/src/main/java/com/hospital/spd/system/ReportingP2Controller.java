package com.hospital.spd.system;

import com.hospital.spd.common.ApiResponse;
import com.hospital.spd.system.service.ReportSubscriptionService;
import com.hospital.spd.system.service.SupplierPerformanceService;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import java.util.Map;

@RestController
public class ReportingP2Controller {
    private static final String REPORT="/report-center/{code}/subscriptions";
    private final SupplierPerformanceService performance;
    private final ReportSubscriptionService subscriptions;

    public ReportingP2Controller(SupplierPerformanceService performance,ReportSubscriptionService subscriptions) {
        this.performance=performance;
        this.subscriptions=subscriptions;
    }

    public record Review(long id,boolean publish) {}
    public record Appeal(long id,String reason) {}
    public record Preference(boolean enabled) {}

    @GetMapping("/supplier-performance")
    public ApiResponse<Map<String,Object>> list() {
        return ApiResponse.ok(performance.list());
    }

    @PostMapping("/supplier-performance/draft")
    public ApiResponse<Boolean> draft(@RequestBody SupplierPerformanceService.Draft body) {
        performance.draft(body);
        return ApiResponse.ok(true);
    }

    @PostMapping("/supplier-performance/review")
    public ApiResponse<Boolean> review(@RequestBody Review body) {
        performance.review(body.id,body.publish);
        return ApiResponse.ok(true);
    }

    @PostMapping("/supplier-performance/appeal")
    public ApiResponse<Boolean> appeal(@RequestBody Appeal body) {
        performance.appeal(body.id,body.reason);
        return ApiResponse.ok(true);
    }

    @GetMapping(REPORT)
    public ApiResponse<Map<String,Object>> status(@PathVariable String code) {
        return ApiResponse.ok(subscriptions.status(code));
    }

    @PostMapping(REPORT)
    public ApiResponse<Boolean> configure(@PathVariable String code,@RequestBody Preference body) {
        subscriptions.configure(code,body.enabled);
        return ApiResponse.ok(true);
    }

    @PostMapping(REPORT+"/generate")
    public ApiResponse<Boolean> generate(@PathVariable String code) {
        subscriptions.generate(code);
        return ApiResponse.ok(true);
    }

    @GetMapping(REPORT+"/download")
    public ResponseEntity<byte[]> download(@PathVariable String code) {
        byte[] file=subscriptions.download(code);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
            .header(HttpHeaders.CONTENT_DISPOSITION,ContentDisposition.attachment().filename(code+".xlsx").build().toString())
            .contentType(MediaType.parseMediaType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet")).body(file);
    }
}
