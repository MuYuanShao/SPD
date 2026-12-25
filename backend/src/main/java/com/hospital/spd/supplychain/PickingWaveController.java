package com.hospital.spd.supplychain;

import com.hospital.spd.common.ApiResponse;
import com.hospital.spd.supplychain.service.PickingWaveService;
import org.springframework.web.bind.annotation.*;
import java.util.*;

@RestController
@RequestMapping("/operational-closure/picking/waves")
public class PickingWaveController {
    private final PickingWaveService service;
    public PickingWaveController(PickingWaveService service){this.service=service;}
    @GetMapping
    public ApiResponse<Map<String,Object>> list(){return ApiResponse.ok(service.list());}
    @PostMapping("/allocate")
    public ApiResponse<Map<String,Object>> allocate(@RequestBody PickingWaveService.Scan request) {
        return ApiResponse.ok(service.allocate(request));
    }
    @PostMapping("/{action}")
    public ApiResponse<Map<String,Object>> change(@PathVariable String action,@RequestBody PickingWaveService.Change request){
        return ApiResponse.ok(service.change(action,request));
    }
}
