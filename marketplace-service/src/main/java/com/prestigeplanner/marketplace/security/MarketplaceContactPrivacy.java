package com.prestigeplanner.marketplace.security;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.prestigeplanner.marketplace.controller.MarketplaceController;
import com.prestigeplanner.marketplace.entity.ServiceBooking;
import com.prestigeplanner.marketplace.entity.ServicePackage;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.core.MethodParameter;
import org.springframework.http.MediaType;
import org.springframework.http.converter.HttpMessageConverter;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.http.server.ServletServerHttpRequest;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.method.annotation.ResponseBodyAdvice;
import java.util.List;
import java.util.Map;

@RestControllerAdvice(assignableTypes = MarketplaceController.class)
public class MarketplaceContactPrivacy implements ResponseBodyAdvice<Object> {
    private final ObjectMapper mapper;
    private final TrustedIdentity identity;
    public MarketplaceContactPrivacy(ObjectMapper mapper, TrustedIdentity identity) {
        this.mapper = mapper;
        this.identity = identity;
    }
    @Override public boolean supports(MethodParameter returnType, Class<? extends HttpMessageConverter<?>> converterType) { return true; }

    @Override public Object beforeBodyWrite(Object body, MethodParameter returnType, MediaType mediaType,
          Class<? extends HttpMessageConverter<?>> converterType, ServerHttpRequest request, ServerHttpResponse response) {
        if (!(request instanceof ServletServerHttpRequest servlet)) return body;
        HttpServletRequest raw = servlet.getServletRequest();
        String userId = null;
        try { Jwt jwt = identity.require(raw); userId = jwt.getClaimAsString("userId"); }
        catch (ResponseStatusException ignored) { /* public requests receive a masked response */ }
        final String actor = userId;
        if (body instanceof List<?> list) return list.stream().map(item -> safe(item, actor)).toList();
        return safe(body, actor);
    }

    private Object safe(Object value, String actor) {
        if (!(value instanceof ServicePackage) && !(value instanceof ServiceBooking)) return value;
        Map<String, Object> fields = mapper.convertValue(value, new TypeReference<>() {});
        boolean reveal = value instanceof ServiceBooking booking && actor != null &&
                (actor.equals(booking.getOrganizerId()) || actor.equals(booking.getVendorId())) &&
                "CONFIRMED".equals(booking.getStatus()) && booking.getDepositVerifiedAt() != null;
        if (!reveal) {
            fields.remove("vendorPhone");
            fields.remove("vendorEmail");
            fields.remove("organizerPhone");
            fields.remove("organizerEmail");
        }
        return fields;
    }
}
