package com.hospital.spd.common;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.mock.web.MockServletContext;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.context.support.AnnotationConfigWebApplicationContext;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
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
        @GetMapping("/fields") ApiResponse<Void> read() { return ApiResponse.ok(null); }
    }

    /** 记录收到的请求体，用来断言清洗后的实际值。 */
    static final java.util.concurrent.atomic.AtomicReference<String> LAST_BODY =
            new java.util.concurrent.atomic.AtomicReference<>();

    @RestController
    static class EchoEndpoint {
        @PostMapping("/echo")
        ApiResponse<String> echo(@RequestBody Map<String, Object> body) {
            LAST_BODY.set(String.valueOf(body.get("name")));
            return ApiResponse.ok(String.valueOf(body.get("name")));
        }
    }

    /**
     * 【产品约束】写入请求里的空格 / 换行**不再报错**：
     * 请求体里的字符串值会被就地清洗掉空白，然后才交给业务层。
     */
    @Test
    void sanitizesWhitespaceInNestedJsonStringsInsteadOfRejecting() throws Exception {
        try (var context = new AnnotationConfigWebApplicationContext()) {
            context.setServletContext(new MockServletContext());
            context.register(MvcConfiguration.class, WebMvcConfig.class, WriteFieldRequestAdvice.class,
                    GlobalExceptionHandler.class, Endpoint.class, EchoEndpoint.class);
            context.refresh();
            var mvc = webAppContextSetup(context).build();
            // 含空格 / 换行 / 制表符 / 全角空格的嵌套字符串值一律放行（code = 0）
            for (String value : new String[]{"a b", "a\\nb", "a\\tb", "a\\u3000b"}) {
                mvc.perform(post("/fields").contentType("application/json")
                                .content("{\"items\":[{\"name\":\"" + value + "\"}]}"))
                        .andExpect(jsonPath("$.code").value(0));
            }
            // JSON 自身的格式空白（换行 + 缩进）同样放行
            mvc.perform(post("/fields").contentType("application/json").content("{\n \"name\": \"ab\"\n}"))
                    .andExpect(jsonPath("$.code").value(0));
            // 读请求不受影响
            mvc.perform(get("/fields").param("name", "a b")).andExpect(jsonPath("$.code").value(0));
        }
    }

    /** 业务层拿到的应该是**清洗后**的值。 */
    @Test
    void businessLayerReceivesSanitizedValues() throws Exception {
        try (var context = new AnnotationConfigWebApplicationContext()) {
            context.setServletContext(new MockServletContext());
            context.register(MvcConfiguration.class, WebMvcConfig.class, WriteFieldRequestAdvice.class,
                    GlobalExceptionHandler.class, Endpoint.class, EchoEndpoint.class);
            context.refresh();
            var mvc = webAppContextSetup(context).build();
            mvc.perform(post("/echo").contentType("application/json")
                            .content("{\"name\":\"  测试 院区\\nA  \"}"))
                    .andExpect(jsonPath("$.data").value("测试院区A"));
            assertEquals("测试院区A", LAST_BODY.get());
        }
    }

    /** 清洗工具本身的行为。 */
    @Test
    void sanitizeRemovesWhitespaceAndKeepsNull() {
        assertEquals(null, WriteFieldWhitespace.sanitize(null));
        assertEquals("ab", WriteFieldWhitespace.sanitize(" a b "));
        assertEquals("ab", WriteFieldWhitespace.sanitize("a\nb"));
        assertEquals("ab", WriteFieldWhitespace.sanitize("a\u3000b"));
        assertEquals("ab", WriteFieldWhitespace.sanitize("ab"));
        assertEquals(true, WriteFieldWhitespace.containsWhitespace("a b"));
        assertEquals(false, WriteFieldWhitespace.containsWhitespace("ab"));
    }

    /**
     * 凭据字段不参与清洗：密码里的空格是有意义的，
     * 静默改写会让「设置的」和「生效的」不一致。
     */
    @Test
    void credentialFieldsAreNotSanitized() {
        assertEquals(true, WriteFieldWhitespace.isCredentialField("password"));
        assertEquals(true, WriteFieldWhitespace.isCredentialField("newPassword"));
        assertEquals(false, WriteFieldWhitespace.isCredentialField("supplierName"));
    }

    /**
     * CSV 导入：引号不配对是真正的格式错误，必须报错；
     * 但行内普通空格 / 换行不再导致整行被拒。
     */
    @Test
    void csvRecordRejectsUnclosedQuotesOnly() {
        assertThrows(IllegalArgumentException.class, () -> WriteFieldWhitespace.requireCsvRecord("a,\"b"));
        WriteFieldWhitespace.requireCsvRecord("a,b c,d");
        WriteFieldWhitespace.requireCsvRecord("\"a b\",c");
    }
}
