package com.hospital.spd.supplychain;

import com.hospital.spd.common.ApiResponse;
import com.hospital.spd.common.PageRequest;
import com.hospital.spd.common.PageResponse;
import com.hospital.spd.supplychain.service.FinanceCreditService;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.util.Map;

@RestController
@RequestMapping("/operational-closure/settlements/finance-credits")
public class FinanceCreditController {
    private final FinanceCreditService service;

    public FinanceCreditController(FinanceCreditService service) {
        this.service = service;
    }

    public record Apply(long settlementItemId, BigDecimal quantity, String reason) {}
    public record Review(Boolean approve, String reason) {}

    @GetMapping
    public ApiResponse<PageResponse<Map<String,Object>>> list(@RequestParam Map<String,String> params) {
        return ApiResponse.ok(service.list(PageRequest.from(params)));
    }

    @PostMapping
    public ApiResponse<Boolean> apply(@RequestBody Apply request) {
        service.apply(request.settlementItemId(), request.quantity(), request.reason());
        return ApiResponse.ok(true);
    }

    @PutMapping("/{id}/review")
    public ApiResponse<Boolean> review(@PathVariable long id, @RequestBody Review request) {
        service.review(id, request.approve(), request.reason());
        return ApiResponse.ok(true);
    }
}
