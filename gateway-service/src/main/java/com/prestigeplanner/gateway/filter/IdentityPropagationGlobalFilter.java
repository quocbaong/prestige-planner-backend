package com.prestigeplanner.gateway.filter;
import com.prestigeplanner.gateway.route.GatewayRouteProperties;
import com.prestigeplanner.gateway.filter.CorrelationIdFilter;
import com.prestigeplanner.gateway.security.JwtVerificationGlobalFilter;

import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.core.Ordered;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.util.StringUtils;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

@org.springframework.stereotype.Component
public class IdentityPropagationGlobalFilter implements GlobalFilter, Ordered {
    @Override public int getOrder(){return -70;}
    @Override public Mono<Void> filter(ServerWebExchange exchange,GatewayFilterChain chain){
        Object claims=exchange.getAttribute(JwtVerificationGlobalFilter.AUTHENTICATED_CLAIMS_ATTRIBUTE);
        if(claims==null)return chain.filter(exchange);
        String id=claim(claims,"userId"); if(!StringUtils.hasText(id))id=claim(claims,"sub");
        String email=claim(claims,"email"); if(!StringUtils.hasText(email))email=claim(claims,"sub");
        String name=claim(claims,"fullName"); if(!StringUtils.hasText(name))name=claim(claims,"name");
        String role=claim(claims,"role"); String subject=claim(claims,"sub");
        final String userId=id,userEmail=email,userName=name,userRole=role,userSubject=subject;
        ServerWebExchange next=exchange.mutate().request(exchange.getRequest().mutate().headers(h->{
            if(StringUtils.hasText(userId))h.set("X-User-Id",userId);
            if(StringUtils.hasText(userEmail)&&userEmail.contains("@"))h.set("X-User-Email",userEmail);
            if(StringUtils.hasText(userName))h.set("X-User-Name",userName);
            if(StringUtils.hasText(userRole))h.set("X-User-Role",userRole);
            if(StringUtils.hasText(userSubject))h.set("X-Subject",userSubject);
            if(StringUtils.hasText(userId))h.set("X-Identity-Verified","true");
        }).build()).build();
        return chain.filter(next);
    }
    private static String claim(Object claims,String name){
        if(claims instanceof Jwt jwt)return jwt.getClaimAsString(name);
        if(claims instanceof io.jsonwebtoken.Claims jwt)return jwt.get(name,String.class);
        return null;
    }
}
