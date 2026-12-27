package com.hospital.spd.supplychain;
import com.hospital.spd.common.ApiResponse;
import com.hospital.spd.common.PageRequest;
import com.hospital.spd.common.PageResponse;
import com.hospital.spd.supplychain.service.ChargeCostService;
import org.springframework.web.bind.annotation.*;
import java.util.*;

@RestController
@RequestMapping("/system-config/charge-cost")
public class ChargeCostController {
    private final ChargeCostService service;
    public ChargeCostController(ChargeCostService service){this.service=service;}
    @GetMapping("/pending")
    public ApiResponse<PageResponse<Map<String,Object>>> pending(@RequestParam Map<String,String> params){
        return ApiResponse.ok(service.pending(PageRequest.from(params)));
    }
    @PostMapping("/complete") public ApiResponse<Boolean> complete(@RequestBody ChargeCostService.Completion input){
        service.complete(input);
        return ApiResponse.ok(true);
    }
    @GetMapping public ApiResponse<List<Map<String,Object>>> list(){return ApiResponse.ok(service.rules());}
    @PostMapping public ApiResponse<Boolean> save(@RequestBody ChargeCostService.Rule rule){
        service.save(rule);
        return ApiResponse.ok(true);
    }
}
