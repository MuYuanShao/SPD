package com.hospital.spd.supplychain;

import com.hospital.spd.common.ApiResponse;
import com.hospital.spd.supplychain.service.PeerStockService;
import org.springframework.web.bind.annotation.*;
import java.util.Map;

@RestController
public class PeerStockController {
    private final PeerStockService service;
    public PeerStockController(PeerStockService service) { this.service=service; }

    @GetMapping("/master-data/warehouses/peer-transfers")
    public ApiResponse<Map<String,Object>> transfers() { return ApiResponse.ok(service.options(false)); }

    @PostMapping("/master-data/warehouses/peer-transfers")
    public ApiResponse<Long> move(@RequestBody PeerStockService.Transfer request) {
        return ApiResponse.ok(service.move(request));
    }

    @GetMapping("/stock-returns/free-exchanges")
    public ApiResponse<Map<String,Object>> exchanges() { return ApiResponse.ok(service.options(true)); }

    @PostMapping("/stock-returns/free-exchanges")
    public ApiResponse<Long> exchange(@RequestBody PeerStockService.Exchange request) {
        return ApiResponse.ok(service.exchange(request));
    }
}
