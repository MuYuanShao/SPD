package com.hospital.spd.supplychain;

import com.hospital.spd.common.ApiResponse;
import com.hospital.spd.supplychain.service.LowUnitTraceService;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/udi-traceability/units")
public class LowUnitTraceController {
    private final LowUnitTraceService units;
    public LowUnitTraceController(LowUnitTraceService units) { this.units=units; }
    public record Children(List<String> codes) {}
    public record Correction(String replacement,String reason) {}
    public record Decision(@jakarta.validation.constraints.NotNull Boolean approved) {}

    @PostMapping("/{parent}/children")
    public ApiResponse<Map<String,Object>> register(@PathVariable long parent,@RequestBody Children body) {
        return ApiResponse.ok(units.register(parent,body.codes()));
    }

    @PostMapping("/{trace}/corrections")
    public ApiResponse<Map<String,Object>> correct(@PathVariable long trace,@RequestBody Correction body) {
        return ApiResponse.ok(units.correct(trace,body.replacement(),body.reason()));
    }

    @GetMapping("/corrections")
    public ApiResponse<List<Map<String,Object>>> pending() { return ApiResponse.ok(units.pending()); }

    @PostMapping("/corrections/{id}/review")
    public ApiResponse<Map<String,Object>> review(@PathVariable long id,@jakarta.validation.Valid @RequestBody Decision body) {
        return ApiResponse.ok(units.review(id,body.approved()));
    }
}
