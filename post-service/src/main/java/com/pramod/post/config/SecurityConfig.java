package com.pramod.post.config;

import com.pramod.common.security.HeaderAuthSecurity;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.web.SecurityFilterChain;

@Configuration
public class SecurityConfig {

    @Bean
    public SecurityFilterChain filterChain(HttpSecurity http) throws Exception {
        return HeaderAuthSecurity.apply(http)
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers("/images/**").permitAll() // loaded by <img> tags, which send no token
                        .requestMatchers(HeaderAuthSecurity.PUBLIC_PATHS).permitAll()
                        .anyRequest().authenticated())
                .build();
    }
}
