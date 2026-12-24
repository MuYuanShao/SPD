package com.hospital.spd.supplychain;

import com.hospital.spd.common.ApiResponse;
import com.hospital.spd.supplychain.service.ProcurementControlService;
import org.springframework.web.bind.annotation.*;
import java.util.Map;

@RestController
public class ProcurementControlController {
    private final ProcurementControlService service;
    public ProcurementControlController(ProcurementControlService service) {this.service=service;}
    @GetMapping("/purchase-orders/control")
    public ApiResponse<?> controls(){return ApiResponse.ok(service.list(false));}
    @GetMapping("/receiving-orders/putaway")
    public ApiResponse<?> shelves(){return ApiResponse.ok(service.list(true));}
    @PostMapping("/purchase-orders/control/{action}")
    public ApiResponse<?> change(@PathVariable String action,@RequestBody ProcurementControlService.Command request){
        return ApiResponse.ok(service.change(false,action,request));
    }
    @PostMapping("/receiving-orders/putaway/{action}")
    public ApiResponse<?> shelf(@PathVariable String action,@RequestBody ProcurementControlService.Command request){
        return ApiResponse.ok(service.change(true,action,request));
    }
}
