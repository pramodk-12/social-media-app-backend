package com.pramod.gateway.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.web.server.ServerHttpSecurity;
import org.springframework.security.web.server.SecurityWebFilterChain;

@Configuration
public class SecurityConfig {

    @Bean
    public SecurityWebFilterChain springSecurityFilterChain(ServerHttpSecurity http) throws Exception {
        http
                // No cookies or sessions: every call carries its bearer token, so there is nothing to forge
                .csrf(ServerHttpSecurity.CsrfSpec::disable)
                // Authentication happens in JwtAuthFilter, a gateway filter, which sees the route; this
                // chain only switches off Spring Security's defaults (login page, basic auth)
                .httpBasic(ServerHttpSecurity.HttpBasicSpec::disable)
                .formLogin(ServerHttpSecurity.FormLoginSpec::disable)
                .authorizeExchange(auth -> auth
                        .anyExchange().permitAll()
                );

        return http.build();
    }
}
