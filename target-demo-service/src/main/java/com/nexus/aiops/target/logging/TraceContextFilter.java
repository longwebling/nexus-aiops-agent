package com.nexus.aiops.target.logging;

import com.nexus.aiops.target.config.TargetRuntimeConfig;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.UUID;

/**
 * Injects traceId/endpoint into MDC for JSONL log correlation and enforces
 * dynamic endpoint rate limits applied by mcp-ops-server.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class TraceContextFilter extends OncePerRequestFilter {

    private static final Logger log = LoggerFactory.getLogger(TraceContextFilter.class);
    private final TargetRuntimeConfig runtimeConfig;

    public TraceContextFilter(TargetRuntimeConfig runtimeConfig) {
        this.runtimeConfig = runtimeConfig;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
            throws ServletException, IOException {
        String traceId = request.getHeader("X-Trace-Id");
        if (traceId == null || traceId.isBlank()) {
            traceId = "tr-" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        }
        String uri = request.getRequestURI();
        MDC.put("traceId", traceId);
        MDC.put("endpoint", uri);
        response.setHeader("X-Trace-Id", traceId);

        try {
            if (uri.startsWith("/api/") && !runtimeConfig.tryAcquireRateLimit(uri)) {
                log.warn("Dynamic rate limit exceeded for endpoint={}", uri);
                response.setStatus(HttpStatus.TOO_MANY_REQUESTS.value());
                response.setContentType("application/json;charset=UTF-8");
                response.getWriter().write("{\"error\":\"RATE_LIMITED\",\"endpoint\":\"" + uri + "\"}");
                return;
            }
            filterChain.doFilter(request, response);
        } finally {
            MDC.clear();
        }
    }
}
