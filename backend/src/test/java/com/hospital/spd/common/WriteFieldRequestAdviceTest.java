package com.hospital.spd.common;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.mock.web.MockServletContext;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.context.support.AnnotationConfigWebApplicationContext;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;

import java.util.Map;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.setup.MockMvcBuilders.webAppContextSetup;

class WriteFieldRequestAdviceTest {
    @Configuration
    @EnableWebMvc
    static class MvcConfiguration {
        @Bean ObjectMapper objectMapper() { return new ObjectMapper(); }
    }

    @RestController
    static class Endpoint {
        @PostMapping("/fields") ApiResponse<Void> write(@RequestBody Map<String, Object> body) { return ApiResponse.ok(null); }
        @PostMapping("/upload") ApiResponse<String> upload(@RequestParam("file") org.springframework.web.multipart.MultipartFile file) {
            return ApiResponse.ok(file.getOriginalFilename());
        }
        @PostMapping({"/system-notices", "/stock-returns", "/pending-product-applications"})
        ApiResponse<Map<String, Object>> submit(@RequestBody Map<String, Object> body) { return ApiResponse.ok(body); }
        @PutMapping({"/pending-product-applications/A1/update", "/pending-product-applications/A1/resubmit"})
        ApiResponse<Map<String, Object>> edit(@RequestBody Map<String, Object> body) { return ApiResponse.ok(body); }
        @GetMapping("/fields") ApiResponse<Void> read() { return ApiResponse.ok(null); }
        @PostMapping("/print-templates") ApiResponse<Void> createTemplate(@RequestBody Map<String, Object> body) { return ApiResponse.ok(null); }
        @PutMapping("/print-templates/by-id/1") ApiResponse<Void> updateTemplate(@RequestBody Map<String, Object> body) { return ApiResponse.ok(null); }
        @PostMapping("/operational-closure/cold-chain/exceptions") ApiResponse<Void> registerColdChainException(@RequestBody Map<String, Object> body) { return ApiResponse.ok(null); }
    }

    @Test
    void rejectsNestedJsonStringsAndWriteParametersWhileAcceptingJsonFormattingAndReadFilters() throws Exception {
        try (var context = new AnnotationConfigWebApplicationContext()) {
            context.setServletContext(new MockServletContext());
            context.register(MvcConfiguration.class, WebMvcConfig.class, WriteFieldRequestAdvice.class,
                    GlobalExceptionHandler.class, Endpoint.class);
            context.refresh();
            var mvc = webAppContextSetup(context).build();
            for (String value : new String[]{"a b", "a\\nb", "a\\tb", "a\\u3000b"}) {
                mvc.perform(post("/fields").contentType("application/json")
                                .content("{\"items\":[{\"name\":\"" + value + "\"}]}"))
                        .andExpect(jsonPath("$.code").value(400))
                        .andExpect(jsonPath("$.message").value("不支持空格及换行符存在！"));
            }
            mvc.perform(post("/fields").param("name", "a b").contentType("application/json").content("{}"))
                    .andExpect(jsonPath("$.code").value(0));
            mvc.perform(post("/fields").contentType("application/json").content("{\n \"name\": \"ab\"\n}"))
                    .andExpect(jsonPath("$.code").value(0));
            mvc.perform(get("/fields").param("name", "a b")).andExpect(jsonPath("$.code").value(0));
            String spacedName = "营业执照 (1).pdf";
            mvc.perform(multipart("/upload").file(new MockMultipartFile("file", spacedName,
                            "application/pdf", new byte[]{'%', 'P', 'D', 'F', '-'}))
                            .with(request -> { request.setMethod("POST"); return request; }))
                    .andExpect(jsonPath("$.code").value(0))
                    .andExpect(jsonPath("$.data").value(spacedName));
            String template = """
                    {"templateCode":"label-a","templateName":"Label A","fieldsJson":"Printed by SPD","remark":"Line 1\\nLine 2"}
                    """;
            mvc.perform(post("/print-templates").contentType("application/json").content(template))
                    .andExpect(jsonPath("$.code").value(0));
            mvc.perform(put("/print-templates/by-id/1").contentType("application/json").content(template))
                    .andExpect(jsonPath("$.code").value(0));
            mvc.perform(post("/print-templates").contentType("application/json")
                            .content(template.replace("label-a", "label a")))
                    .andExpect(jsonPath("$.code").value(400));
            String catalog = "{\"productCode\":\"P1\",\"specModel\":\"10 ml\"}";
            mvc.perform(post("/pending-product-applications").contentType("application/json").content(catalog))
                    .andExpect(jsonPath("$.data.specModel").value("10 ml"));
            for (String action : new String[]{"update", "resubmit"}) {
                mvc.perform(put("/pending-product-applications/A1/" + action).contentType("application/json").content(catalog))
                        .andExpect(jsonPath("$.data.specModel").value("10 ml"));
            }
            mvc.perform(post("/pending-product-applications").contentType("application/json").content(catalog.replace("P1", "P 1")))
                    .andExpect(jsonPath("$.code").value(400));
            mvc.perform(post("/system-notices").contentType("application/json").content("{\"content\":\"Line 1\\nLine 2\"}"))
                    .andExpect(jsonPath("$.data.content").value("Line 1\nLine 2"));
            mvc.perform(post("/stock-returns").contentType("application/json").content("{\"reason\":\"包装 破损\"}"))
                    .andExpect(jsonPath("$.data.reason").value("包装 破损"));
            String coldChainPath = "/operational-closure/cold-chain/exceptions";
            String exception = """
                    {"warehouseName":"中心库 A","productCode":"COLD-01","temperature":0,"severity":"high"}
                    """;
            mvc.perform(post(coldChainPath).contentType("application/json").content(exception))
                    .andExpect(jsonPath("$.code").value(0));
            mvc.perform(post(coldChainPath).contentType("application/json").content(exception.replace("COLD-01", "COLD 01")))
                    .andExpect(jsonPath("$.code").value(400));
        }
    }
}
