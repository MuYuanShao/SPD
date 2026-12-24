package com.hospital.spd.supplychain;

import com.hospital.spd.common.ApiResponse;
import com.hospital.spd.supplychain.service.DeliveryOcrService;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import java.io.IOException;
import java.util.*;

@RestController
@RequestMapping("/receiving-orders/ocr")
public class DeliveryOcrController {
    private final DeliveryOcrService service;
    public DeliveryOcrController(DeliveryOcrService service){this.service=service;}

    @GetMapping
    public ApiResponse<List<Map<String,Object>>> recent(){return ApiResponse.ok(service.recent());}
    @GetMapping("/{id}")
    public ApiResponse<Map<String,Object>> read(@PathVariable long id){return ApiResponse.ok(service.read(id));}
    @PostMapping
    public ApiResponse<Long> upload(@RequestParam MultipartFile file) throws IOException {
        if(file.getSize()>8388608) throw new IllegalArgumentException("原件不能超过8MB");
        return ApiResponse.ok(service.upload(file.getBytes()));
    }
    @PostMapping("/{id}/confirm")
    public ApiResponse<Boolean> confirm(@PathVariable long id,@RequestBody DeliveryOcrService.Review review){
        service.confirm(id,review);
        return ApiResponse.ok(true);
    }
}
