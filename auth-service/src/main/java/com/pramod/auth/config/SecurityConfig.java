package com.pramod.auth.config;

import com.pramod.auth.tokens.JwksController;
import com.pramod.common.security.HeaderAuthSecurity;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;

@Configuration
public class SecurityConfig {

    @Bean
    public SecurityFilterChain securityFilterChain(HttpSecurity http) throws Exception {
        return HeaderAuthSecurity.apply(http)
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers("/auth/**").permitAll() // login, register, refresh, logout
                        .requestMatchers(JwksController.PATH).permitAll() // public keys, for verifiers
                        .requestMatchers(HeaderAuthSecurity.PUBLIC_PATHS).permitAll()
                        .anyRequest().denyAll()                  // nothing else lives here
                )
                .build();
    }

    @Bean
    public BCryptPasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }
}
