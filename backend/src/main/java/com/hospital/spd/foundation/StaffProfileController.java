package com.hospital.spd.foundation;

import com.hospital.spd.common.ApiResponse;
import com.hospital.spd.foundation.service.StaffProfileService;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

@RestController
@RequestMapping("/users/staff")
public class StaffProfileController {
    private final StaffProfileService staff;

    public StaffProfileController(StaffProfileService staff) {
        this.staff = staff;
    }

    @GetMapping
    public ApiResponse<Map<String,Object>> list(@RequestParam Map<String,String> params) {
        return ApiResponse.ok(staff.list(params));
    }

    @PostMapping
    public ApiResponse<Long> create(@RequestBody StaffProfileService.Input input) {
        return ApiResponse.ok(staff.save(null, input));
    }

    @PutMapping("/{id}")
    public ApiResponse<Long> update(@PathVariable long id, @RequestBody StaffProfileService.Input input) {
        return ApiResponse.ok(staff.save(id, input));
    }
}
