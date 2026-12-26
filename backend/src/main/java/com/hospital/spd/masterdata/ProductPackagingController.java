package com.hospital.spd.masterdata;

import com.hospital.spd.common.ApiResponse;
import com.hospital.spd.masterdata.service.ProductPackagingService;
import org.springframework.web.bind.annotation.*;
import java.util.Map;

@RestController
@RequestMapping("/master-data/hospital-products/{productCode}/packaging")
public class ProductPackagingController {
    private final ProductPackagingService service;
    public ProductPackagingController(ProductPackagingService service) { this.service=service; }

    @GetMapping
    public ApiResponse<Map<String,Object>> list(@PathVariable String productCode) {
        return ApiResponse.ok(service.list(productCode));
    }
    @PostMapping
    public ApiResponse<Map<String,Object>> save(@PathVariable String productCode,
                                                @RequestBody ProductPackagingService.Change body) {
        return ApiResponse.ok(service.save(productCode,body));
    }
    @GetMapping("/convert")
    public ApiResponse<Map<String,Object>> convert(@PathVariable String productCode,
            @RequestParam(defaultValue="") String deptCode, @RequestParam String barcode,
            @RequestParam(required=false) Long quantity, @RequestParam(required=false) Long versionId) {
        return ApiResponse.ok(service.convert(productCode,deptCode,barcode,quantity,versionId));
    }
}
