package com.gagan.order.controller;

import com.gagan.order.dto.CreateOrderRequest;
import com.gagan.order.dto.OrderResponse;
import com.gagan.order.security.OrderUserPrincipal;
import com.gagan.order.service.OrderCheckoutService;
import com.gagan.order.service.OrderCheckoutService.CheckoutOutcome;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/api/v1/orders")
public class OrderController {

    private static final String IDEMPOTENCY_KEY_HEADER = "Idempotency-Key";

    private final OrderCheckoutService orderCheckoutService;

    public OrderController(OrderCheckoutService orderCheckoutService) {
        this.orderCheckoutService = orderCheckoutService;
    }

    @PostMapping
    public ResponseEntity<OrderResponse> createOrder(
            @RequestHeader(value = IDEMPOTENCY_KEY_HEADER, required = false) String idempotencyKey,
            @Valid @RequestBody CreateOrderRequest request,
            @AuthenticationPrincipal OrderUserPrincipal principal
    ) {
        CheckoutOutcome outcome = orderCheckoutService.checkout(principal.userId(), idempotencyKey, request);
        HttpStatus status = outcome.replayed() ? HttpStatus.OK : HttpStatus.CREATED;
        return ResponseEntity.status(status).body(outcome.order());
    }

    @GetMapping("/{orderId}")
    public ResponseEntity<OrderResponse> getOrderById(
            @PathVariable Long orderId,
            @AuthenticationPrincipal OrderUserPrincipal principal
    ) {
        return ResponseEntity.ok(orderCheckoutService.getOrderById(orderId, principal));
    }

    @GetMapping 
    public ResponseEntity<List<OrderResponse>> getMyOrders(
            @AuthenticationPrincipal OrderUserPrincipal principal
    ) {
        return ResponseEntity.ok(orderCheckoutService.getMyOrders(principal));
    }
    
    @PostMapping("/{orderId}/cancel")
    public ResponseEntity<OrderResponse> cancelOrder(
            @PathVariable Long orderId,
            @AuthenticationPrincipal OrderUserPrincipal principal
    ) {
        return ResponseEntity.ok(orderCheckoutService.cancelOrder(orderId, principal));
    }
}