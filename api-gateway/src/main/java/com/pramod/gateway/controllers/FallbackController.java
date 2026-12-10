package com.pramod.gateway.controllers;

import com.pramod.gateway.web.ProblemResponseWriter;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ServerWebExchange;

/** Target of the circuit breakers' fallbackUri: forward:/fallback/{service}. */
@RestController
@RequestMapping("/fallback")
public class FallbackController {

    // Every HTTP method: a forwarded request keeps its original method (POST, DELETE, ...)
    @RequestMapping("/{service}")
    public ResponseEntity<ProblemDetail> fallback(@PathVariable String service, ServerWebExchange exchange) {
        ProblemDetail problem = ProblemResponseWriter.problem(exchange, HttpStatus.SERVICE_UNAVAILABLE,
                "The " + service + " service is temporarily unavailable. Please retry later.");
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(problem);
    }
}
