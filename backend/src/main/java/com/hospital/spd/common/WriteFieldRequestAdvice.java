package com.hospital.spd.common;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.node.TextNode;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.core.MethodParameter;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpInputMessage;
import org.springframework.http.converter.HttpMessageConverter;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.servlet.mvc.method.annotation.RequestBodyAdviceAdapter;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Type;

/**
 * Cleans whitespace out of JSON string values before Jackson binds them.
 *
 * 【产品约束】写入请求里出现空格 / 换行**不再报错**：
 * 之前这里是逐个字符串校验，遇到空白就抛「不支持空格及换行符存在！」，
 * 用户即使什么都没填错也会保存失败。
 * 现在改为：把所有字符串值里的空白**就地清洗掉**再交给业务层，
 * 与前端 http.ts 的 sanitizeWritePayload 保持同一套处理方式。
 *
 * 仍然会拒绝的只有一种情况：请求体不是合法 JSON（由 Jackson 自身报错）。
 */
@ControllerAdvice
public class WriteFieldRequestAdvice extends RequestBodyAdviceAdapter {
    private final ObjectMapper mapper;
    private final HttpServletRequest request;

    public WriteFieldRequestAdvice(ObjectMapper mapper, HttpServletRequest request) {
        this.mapper = mapper;
        this.request = request;
    }

    @Override
    public boolean supports(MethodParameter parameter, Type targetType,
                            Class<? extends HttpMessageConverter<?>> converterType) {
        String path = request.getRequestURI().substring(request.getContextPath().length());
        return MappingJackson2HttpMessageConverter.class.isAssignableFrom(converterType)
                && WriteFieldWhitespace.applies(request.getMethod(), path);
    }

    @Override
    public HttpInputMessage beforeBodyRead(HttpInputMessage input, MethodParameter parameter, Type targetType,
                                          Class<? extends HttpMessageConverter<?>> converterType) throws IOException {
        byte[] body = input.getBody().readAllBytes();
        byte[] cleaned = clean(body);
        byte[] payload = cleaned == null ? body : cleaned;
        return new HttpInputMessage() {
            @Override public HttpHeaders getHeaders() { return input.getHeaders(); }
            @Override public InputStream getBody() { return new ByteArrayInputStream(payload); }
        };
    }

    /**
     * 解析请求体并把其中所有字符串值的空白清洗掉。
     *
     * @return 清洗后的字节数组；请求体不是合法 JSON 时返回 null（原样放行，
     *         让 Jackson 抛出标准的「请求体不可读」错误）。
     */
    private byte[] clean(byte[] body) {
        try {
            JsonNode root = mapper.readTree(body);
            if (root == null || !sanitize(root)) return null;
            return mapper.writeValueAsBytes(root);
        } catch (IOException ex) {
            return null;
        }
    }

    /**
     * 递归清洗节点中的字符串值。
     *
     * @return 是否有任何值被修改（没有修改时不必重新序列化）
     */
    private boolean sanitize(JsonNode node) {
        boolean changed = false;
        if (node instanceof ObjectNode objectNode) {
            var fields = objectNode.fields();
            while (fields.hasNext()) {
                var entry = fields.next();
                String name = entry.getKey();
                JsonNode value = entry.getValue();
                if (value instanceof TextNode textNode) {
                    if (WriteFieldWhitespace.isCredentialField(name)) continue;
                    String sanitized = WriteFieldWhitespace.sanitize(textNode.asText());
                    if (!sanitized.equals(textNode.asText())) {
                        objectNode.put(name, sanitized);
                        changed = true;
                    }
                } else if (sanitize(value)) {
                    changed = true;
                }
            }
            return changed;
        }
        if (node instanceof ArrayNode arrayNode) {
            for (int index = 0; index < arrayNode.size(); index += 1) {
                JsonNode value = arrayNode.get(index);
                if (value instanceof TextNode textNode) {
                    String sanitized = WriteFieldWhitespace.sanitize(textNode.asText());
                    if (!sanitized.equals(textNode.asText())) {
                        arrayNode.set(index, TextNode.valueOf(sanitized));
                        changed = true;
                    }
                } else if (sanitize(value)) {
                    changed = true;
                }
            }
            return changed;
        }
        return false;
    }
}
