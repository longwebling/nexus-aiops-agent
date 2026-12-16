package com.nexus.aiops.target.controller;

import com.nexus.aiops.target.service.LlmGatewayClientException;
import com.nexus.aiops.target.service.OrderBusinessService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.util.Map;
import java.util.concurrent.RejectedExecutionException;

@RestController
@RequestMapping("/api/orders")
public class OrderController {

    private static final Logger log = LoggerFactory.getLogger(OrderController.class);
    private final OrderBusinessService orderBusinessService;

    public OrderController(OrderBusinessService orderBusinessService) {
        this.orderBusinessService = orderBusinessService;
    }

    @GetMapping("/search")
    public Map<String, Object> search(
            @RequestParam(required = false) Long userId,
            @RequestParam(required = false) String buyerPhone,
            @RequestParam(defaultValue = "20") Integer pageSize
    ) {
        return orderBusinessService.searchOrders(userId, buyerPhone, pageSize);
    }

    @PostMapping("/checkout")
    public Map<String, Object> checkout(@RequestBody(required = false) Map<String, Object> body) {
        String orderNo = body != null && body.get("orderNo") != null ? String.valueOf(body.get("orderNo")) : null;
        BigDecimal rawAmount = body != null && body.get("rawAmount") != null
                ? new BigDecimal(String.valueOf(body.get("rawAmount")))
                : new BigDecimal("199.00");
        String promoCode = body != null && body.get("promoCode") != null ? String.valueOf(body.get("promoCode")) : null;
        return orderBusinessService.checkout(orderNo, rawAmount, promoCode);
    }

    @PostMapping("/fulfill-async")
    public Map<String, Object> fulfillAsync(@RequestBody(required = false) Map<String, Object> body) {
        String orderNo = body != null && body.get("orderNo") != null ? String.valueOf(body.get("orderNo")) : null;
        return orderBusinessService.fulfillAsync(orderNo);
    }

    @PostMapping("/ai-risk-check")
    public Map<String, Object> aiRiskCheck(@RequestBody(required = false) Map<String, Object> body) {
        String orderNo = body != null && body.get("orderNo") != null ? String.valueOf(body.get("orderNo")) : null;
        double amount = body != null && body.get("amount") != null ? Double.parseDouble(String.valueOf(body.get("amount"))) : 599.0;
        return orderBusinessService.aiRiskCheck(orderNo, amount);
    }

    @ExceptionHandler(LlmGatewayClientException.class)
    public ResponseEntity<Map<String, Object>> handleGatewayError(LlmGatewayClientException ex) {
        log.error("AI gateway downstream failure: {}", ex.getMessage(), ex);
        HttpStatus status = ex.getHttpStatus() == 429 ? HttpStatus.TOO_MANY_REQUESTS : HttpStatus.BAD_GATEWAY;
        return ResponseEntity.status(status).body(Map.of(
                "error", "LLM_GATEWAY_ERROR",
                "httpStatus", ex.getHttpStatus(),
                "message", ex.getMessage()
        ));
    }

    @ExceptionHandler(RejectedExecutionException.class)
    public ResponseEntity<Map<String, Object>> handlePoolRejected(RejectedExecutionException ex) {
        log.error("Business thread pool rejected task: {}", ex.getMessage(), ex);
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(Map.of(
                "error", "THREAD_POOL_REJECTED",
                "message", ex.getMessage()
        ));
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<Map<String, Object>> handleGenericError(Exception ex) {
        log.error("Unhandled order service error: {}", ex.getMessage(), ex);
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).body(Map.of(
                "error", ex.getClass().getSimpleName(),
                "message", ex.getMessage() == null ? "Internal server error" : ex.getMessage()
        ));
    }
}
