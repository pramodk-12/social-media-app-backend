package com.pramod.common.security;

import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;

/**
 * Security setup shared by the services behind the API gateway.
 * The gateway validates the JWT; services trust the identity headers it forwards,
 * which only holds while services are reachable through the gateway alone.
 */
public final class HeaderAuthSecurity {

    /**
     * Paths every service serves without authentication: error dispatch, health checks, metrics
     * and API docs. In containers the actuator paths answer only on the management port, which
     * is never published, so Prometheus can scrape them while the outside world cannot.
     */
    public static final String[] PUBLIC_PATHS = {
            "/error",
            "/actuator/health",
            "/actuator/health/**",
            "/actuator/info",
            "/actuator/prometheus",
            // Replay is idempotent and only resends this service's own dead letters; like the
            // rest of the actuator, it is reachable on the unpublished management port alone
            "/actuator/deadletters",
            "/actuator/deadletters/**",
            "/v3/api-docs/**",
            "/swagger-ui/**",
            "/swagger-ui.html"
    };

    private HeaderAuthSecurity() {
    }

    /**
     * Stateless, header-authenticated, with 401s in problem format.
     * Callers add their own authorizeHttpRequests rules.
     */
    public static HttpSecurity apply(HttpSecurity http) throws Exception {
        return http
                .csrf(AbstractHttpConfigurer::disable)
                .httpBasic(AbstractHttpConfigurer::disable)
                .formLogin(AbstractHttpConfigurer::disable)
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .addFilterBefore(new HeaderAuthenticationFilter(), UsernamePasswordAuthenticationFilter.class)
                .exceptionHandling(ex -> ex.authenticationEntryPoint(new ProblemDetailAuthenticationEntryPoint()));
    }
}
