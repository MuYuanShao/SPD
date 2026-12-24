package com.hospital.spd.supplychain;

import com.hospital.spd.common.ApiResponse;
import com.hospital.spd.supplychain.service.FinanceLedgerService;
import org.springframework.web.bind.annotation.*;
import java.util.Map;

@RestController
@RequestMapping("/invoices/finance")
public class FinanceLedgerController {
    private final FinanceLedgerService ledger;
    public FinanceLedgerController(FinanceLedgerService ledger) { this.ledger = ledger; }

    @GetMapping
    public ApiResponse<Map<String,Object>> detail(@RequestParam String period) {
        return ApiResponse.ok(ledger.detail(period));
    }

    @PostMapping("/{action}")
    public ApiResponse<Map<String,Object>> execute(@PathVariable String action, @RequestBody FinanceLedgerService.Command body) {
        return ApiResponse.ok(ledger.execute(action,body));
    }
}
