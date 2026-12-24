package com.hospital.spd.supplychain;

import com.hospital.spd.common.ApiResponse;
import com.hospital.spd.supplychain.service.DeliveryHandoffService;
import org.springframework.web.bind.annotation.*;
import java.util.Map;

@RestController
@RequestMapping("/operational-closure/deliveries/{no}/handoff")
public class DeliveryHandoffController {
    private final DeliveryHandoffService service;
    public DeliveryHandoffController(DeliveryHandoffService service) { this.service=service; }
    @GetMapping
    public ApiResponse<Map<String,Object>> read(@PathVariable String no) {return ApiResponse.ok(service.read(no));}
    @PutMapping
    public ApiResponse<Map<String,Object>> save(@PathVariable String no,@RequestBody DeliveryHandoffService.Change body) {
        return ApiResponse.ok(service.save(no,body));
    }
}
