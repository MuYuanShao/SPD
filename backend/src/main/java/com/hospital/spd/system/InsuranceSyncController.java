package com.hospital.spd.system;

import com.hospital.spd.common.ApiResponse;
import com.hospital.spd.system.service.InsuranceDictionaryService;
import com.hospital.spd.system.service.InsuranceSyncService;
import org.springframework.core.env.Environment;
import org.springframework.web.bind.annotation.*;
import java.util.Map;

@RestController
@RequestMapping("/system/field-options/insurance")
public class InsuranceSyncController {
    private final InsuranceSyncService sync;
    private final InsuranceDictionaryService dictionary;
    private final Environment environment;

    public InsuranceSyncController(InsuranceSyncService sync, InsuranceDictionaryService dictionary, Environment environment) {
        this.sync = sync;
        this.dictionary = dictionary;
        this.environment = environment;
    }

    @GetMapping("/sync")
    public ApiResponse<Map<String,Object>> settings(@RequestParam(defaultValue="1") int page) {
        return ApiResponse.ok(sync.settings(page));
    }

    @PutMapping("/sync")
    public ApiResponse<Boolean> save(@RequestBody InsuranceSyncService.Settings settings) {
        sync.save(settings);
        return ApiResponse.ok(true);
    }

    @PostMapping("/sync/run")
    public ApiResponse<InsuranceSyncService.Result> run() {
        return ApiResponse.ok(sync.manual());
    }

    @GetMapping("/batches/{id}/trial")
    public ApiResponse<Map<String,Object>> trial(@PathVariable long id, @RequestParam int level,
            @RequestParam(defaultValue="") String prefix, @RequestParam(defaultValue="") String keyword,
            @RequestParam(defaultValue="1") int page) {
        if (!environment.matchesProfiles("local","test") || environment.matchesProfiles("prod","production"))
            throw new IllegalArgumentException("仅本地和测试环境允许试选");
        return ApiResponse.ok(dictionary.trial(id,level,prefix,keyword,page));
    }
}
