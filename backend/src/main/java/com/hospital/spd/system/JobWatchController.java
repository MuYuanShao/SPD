package com.hospital.spd.system;

import com.hospital.spd.common.ApiResponse;
import com.hospital.spd.system.service.JobWatch;
import com.hospital.spd.supplychain.service.ExpiryLossService;
import org.springframework.web.bind.annotation.*;
import java.util.Map;

@RestController
public class JobWatchController {
    private final JobWatch watch;
    private final ExpiryLossService losses;
    public JobWatchController(JobWatch watch,ExpiryLossService losses) {
        this.watch=watch; this.losses=losses;
    }
    public record Settings(String key,long recipient,long escalation,String period) {}
    @GetMapping("/system-config/job-watch")
    public ApiResponse<Map<String,Object>> dashboard() { return ApiResponse.ok(watch.dashboard()); }
    @PostMapping("/system-config/job-watch/settings")
    public ApiResponse<Boolean> configure(@RequestBody Settings cmd) {
        watch.configure(cmd.key,cmd.recipient,cmd.escalation);
        return ApiResponse.ok(true);
    }
    @PostMapping("/system-config/job-watch/retry")
    public ApiResponse<Boolean> retry(@RequestBody Settings cmd) {
        watch.retry(cmd.key,cmd.period);
        return ApiResponse.ok(true);
    }
    @GetMapping("/inventory/stocktaking/expiry-loss")
    public ApiResponse<Map<String,Object>> list() { return ApiResponse.ok(losses.list()); }
    @PostMapping("/inventory/stocktaking/expiry-loss/report")
    public ApiResponse<Boolean> report(@RequestBody ExpiryLossService.Request cmd) {
        losses.report(cmd); return ApiResponse.ok(true);
    }
    @PostMapping("/inventory/stocktaking/expiry-loss/conclude")
    public ApiResponse<Boolean> conclude(@RequestBody ExpiryLossService.Request cmd) {
        losses.conclude(cmd); return ApiResponse.ok(true);
    }
}
