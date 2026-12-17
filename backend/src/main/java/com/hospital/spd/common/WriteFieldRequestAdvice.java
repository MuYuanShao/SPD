package com.hospital.spd.common;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.core.MethodParameter;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpInputMessage;
import org.springframework.http.converter.HttpMessageConverter;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.servlet.mvc.method.annotation.RequestBodyAdviceAdapter;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Type;
import java.util.Set;

/** Checks JSON string values before Jackson binds or coerces them. */
@ControllerAdvice
public class WriteFieldRequestAdvice extends RequestBodyAdviceAdapter {
    private static final Set<String> PRINT_TEMPLATE_TEXT_FIELDS = Set.of("templateName", "fieldsJson", "remark");
    private static final Set<String> CATALOG_TEXT_FIELDS = Set.of(
            "productName", "specModel", "brand", "manufacturerName", "supplierName", "storageCondition");
    private static final Set<String> APPLICATION_TEXT_FIELDS = java.util.stream.Stream
            .concat(CATALOG_TEXT_FIELDS.stream(), java.util.stream.Stream.of("changeReason"))
            .collect(java.util.stream.Collectors.toUnmodifiableSet());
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
        String path = request.getRequestURI().substring(request.getContextPath().length());
        Set<String> textFields = allowedTextFields(request.getMethod(), path);
        try (JsonParser parser = mapper.getFactory().createParser(body)) {
            while (parser.nextToken() != null) {
                if (parser.currentToken() == JsonToken.VALUE_STRING) {
                    var context = parser.getParsingContext();
                    if (context.inObject() && context.getParent().inRoot()) {
                        String field = context.getCurrentName();
                        if (textFields.contains(field)) continue;
                    }
                    if (context.inObject() && context.getParent().inObject() && context.getParent().getParent().inRoot()
                            && "additionalFields".equals(context.getParent().getCurrentName())
                            && textFields.contains("productName")
                            && com.hospital.spd.system.service.InsuranceDictionaryService.KEYS.contains(context.getCurrentName()))
                        continue; // Exact dictionary values are checked at submission.
                    WriteFieldWhitespace.requireValid(parser.getText());
                }
            }
        } catch (IOException ex) {
            throw new HttpMessageNotReadableException("Invalid JSON body", ex, input);
        }
        return new HttpInputMessage() {
            @Override public HttpHeaders getHeaders() { return input.getHeaders(); }
            @Override public InputStream getBody() { return new ByteArrayInputStream(body); }
        };
    }

    private static Set<String> allowedTextFields(String method, String path) {
        if ("POST".equals(method)) {
            return switch (path) {
                case "/print-templates" -> PRINT_TEMPLATE_TEXT_FIELDS;
                case "/operational-closure/cold-chain/exceptions" -> Set.of("warehouseName");
                case "/system-notices" -> Set.of("title", "content");
                case "/stock-returns" -> Set.of("reason");
                case "/master-data/hospital-products" -> CATALOG_TEXT_FIELDS;
                case "/pending-product-applications" -> APPLICATION_TEXT_FIELDS;
                default -> Set.of();
            };
        }
        if ("PUT".equals(method)) {
            if (path.matches("/system/field-options/insurance/batches/[0-9]+/activate")) return Set.of("review");
            if (path.startsWith("/print-templates/")) return PRINT_TEMPLATE_TEXT_FIELDS;
            if (path.matches("/pending-product-applications/[^/]+/(update|resubmit)")) return APPLICATION_TEXT_FIELDS;
            if (path.matches("/master-data/hospital-products/[^/]+")) return CATALOG_TEXT_FIELDS;
        }
        return Set.of();
    }
}
