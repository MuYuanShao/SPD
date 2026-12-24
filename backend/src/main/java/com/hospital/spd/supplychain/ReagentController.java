package com.hospital.spd.supplychain;

import com.hospital.spd.common.ApiResponse;
import com.hospital.spd.supplychain.service.ReagentService;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/operational-closure/cold-chain/reagents")
public class ReagentController {
    private final ReagentService service;
    public ReagentController(ReagentService service){ this.service=service; }
    @GetMapping public ApiResponse<?> list(@RequestParam(defaultValue="") String keyword) {
        return ApiResponse.ok(service.list(keyword));
    }
    @PostMapping("/{action}") public ApiResponse<?> execute(@PathVariable String action,@RequestBody ReagentService.Input input) {
        service.execute(action,input);
        return ApiResponse.ok(true);
    }
}
