package com.pramod.user.config;

import com.pramod.common.security.HeaderAuthSecurity;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.web.SecurityFilterChain;

@Configuration
public class SecurityConfig {

    @Bean
    public SecurityFilterChain securityFilterChain(HttpSecurity http) throws Exception {
        return HeaderAuthSecurity.apply(http)
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers(HeaderAuthSecurity.PUBLIC_PATHS).permitAll()
                        .anyRequest().authenticated())
                .build();
    }
}
