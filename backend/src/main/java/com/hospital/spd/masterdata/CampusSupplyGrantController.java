package com.hospital.spd.masterdata;

import com.hospital.spd.common.ApiResponse;
import com.hospital.spd.common.PageRequest;
import com.hospital.spd.masterdata.service.CampusSupplyGrantService;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

@RestController
@RequestMapping("/master-data/warehouses/supply-grants")
public class CampusSupplyGrantController {
    private final CampusSupplyGrantService grants;

    public CampusSupplyGrantController(CampusSupplyGrantService grants) {
        this.grants = grants;
    }

    @GetMapping
    public ApiResponse<Map<String, Object>> list(@RequestParam Map<String, String> params) {
        return ApiResponse.ok(grants.list(PageRequest.from(params)));
    }

    @GetMapping("/options")
    public ApiResponse<Map<String, Object>> options() {
        return ApiResponse.ok(grants.options());
    }

    @PostMapping
    public ApiResponse<Map<String, Long>> create(@Valid @RequestBody CampusSupplyGrantRequest request) {
        return ApiResponse.ok(Map.of("grantId", grants.create(request)));
    }

    @PutMapping("/{id}/revoke")
    public ApiResponse<Map<String, Long>> revoke(@PathVariable long id) {
        grants.revoke(id);
        return ApiResponse.ok(Map.of("grantId", id));
    }
}
