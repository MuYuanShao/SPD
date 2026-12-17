package com.hospital.spd.system;

import com.hospital.spd.common.ApiResponse;
import com.hospital.spd.system.service.InsuranceDictionaryService;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import java.io.IOException;
import java.time.LocalDate;
import java.util.Map;

@RestController
@RequestMapping("/system/field-options/insurance")
public class InsuranceDictionaryController {
    private final InsuranceDictionaryService service;
    private final org.springframework.core.env.Environment environment;

    public InsuranceDictionaryController(InsuranceDictionaryService service, org.springframework.core.env.Environment environment) {
        this.environment = environment;
        this.service = service;
    }

    @GetMapping("/options")
    public ApiResponse<Map<String,Object>> options(@RequestParam(defaultValue="15") int level,
            @RequestParam(defaultValue="") String prefix, @RequestParam(defaultValue="") String keyword,
            @RequestParam(defaultValue="1") int page, @RequestParam(required=false) Long version) {
        return ApiResponse.ok(service.search(null, level, prefix, keyword, page, "", version));
    }

    @GetMapping("/batches")
    public ApiResponse<Map<String,Object>> batches() {
        var result = new java.util.LinkedHashMap<>(service.batches());
        result.put("trialAllowed",environment.matchesProfiles("local","test") && !environment.matchesProfiles("prod","production"));
        return ApiResponse.ok(result);
    }

    @PostMapping("/batches")
    public ApiResponse<Map<String,Object>> stage(@RequestParam MultipartFile file, @RequestParam(required = false) String source,
            @RequestParam LocalDate maintained) throws IOException {
        return ApiResponse.ok(service.stage(file,source,maintained));
    }

    @GetMapping("/batches/{id}")
    public ApiResponse<Map<String,Object>> preview(@PathVariable long id, @RequestParam(defaultValue="") String keyword,
            @RequestParam(defaultValue="1") int page, @RequestParam(defaultValue="") String kind) {
        return ApiResponse.ok(service.search(id,15,"",keyword,page,kind,null));
    }

    public record Review(long expected, boolean rollback, String review) {}

    @PutMapping("/batches/{id}/activate")
    public ApiResponse<Map<String,Object>> activate(@PathVariable long id, @RequestBody Review request) {
        return ApiResponse.ok(service.activate(id,request.expected(),request.rollback(),request.review()));
    }
}
