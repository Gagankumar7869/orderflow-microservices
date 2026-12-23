package com.gagan.order.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.gagan.order.config.LocalSecurityConfig;
import com.gagan.order.constant.OrderErrorCode;
import com.gagan.order.dto.CreateOrderRequest;
import com.gagan.order.dto.OrderItemRequest;
import com.gagan.order.dto.OrderItemResponse;
import com.gagan.order.dto.OrderResponse;
import com.gagan.order.enums.OrderStatus;
import com.gagan.order.exception.GlobalExceptionHandler;
import com.gagan.order.exception.OrderServiceException;
import com.gagan.order.security.LocalHeaderAuthenticationFilter;
import com.gagan.order.security.OrderUserPrincipal;
import com.gagan.order.service.OrderCheckoutService;
import com.gagan.order.service.OrderCheckoutService.CheckoutOutcome;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(OrderController.class)
@ActiveProfiles("local")
@Import({LocalSecurityConfig.class, LocalHeaderAuthenticationFilter.class, GlobalExceptionHandler.class})
class OrderControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @MockitoBean
    private OrderCheckoutService orderCheckoutService;

    @Test
    void createOrder_shouldReturn201Created_whenNewOrderIsCreated() throws Exception {
        CreateOrderRequest request = validRequest();
        OrderResponse response = sampleOrderResponse(10L, 42L);

        when(orderCheckoutService.checkout(eq(42L), eq("idem-001"), any(CreateOrderRequest.class)))
                .thenReturn(new CheckoutOutcome(response, false));

        mockMvc.perform(post("/api/v1/orders")
                        .header("X-User-Id", "42")
                        .header("Idempotency-Key", "idem-001")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.orderId").value(10))
                .andExpect(jsonPath("$.orderReference").value("ORD-REF-10"))
                .andExpect(jsonPath("$.orderStatus").value("CONFIRMED"))
                .andExpect(jsonPath("$.totalAmount").value(100.00));
    }

    @Test
    void createOrder_shouldReturn200Ok_whenOrderIsIdempotentReplay() throws Exception {
        CreateOrderRequest request = validRequest();
        OrderResponse response = sampleOrderResponse(10L, 42L);

        when(orderCheckoutService.checkout(eq(42L), eq("idem-001"), any(CreateOrderRequest.class)))
                .thenReturn(new CheckoutOutcome(response, true));

        mockMvc.perform(post("/api/v1/orders")
                        .header("X-User-Id", "42")
                        .header("Idempotency-Key", "idem-001")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.orderId").value(10));
    }

    @Test
    void createOrder_shouldReturn401Unauthorized_whenAuthHeaderIsMissing() throws Exception {
        mockMvc.perform(post("/api/v1/orders")
                        .header("Idempotency-Key", "idem-001")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(validRequest())))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.errorCode").value("30011"))
                .andExpect(jsonPath("$.timestamp").isNotEmpty());

        verifyNoInteractions(orderCheckoutService);
    }

    @Test
    void createOrder_shouldReturn400WithFieldErrors_whenValidationFails() throws Exception {
        CreateOrderRequest invalidRequest = new CreateOrderRequest(
                "not-an-email",
                "",
                List.of()
        );

        mockMvc.perform(post("/api/v1/orders")
                        .header("X-User-Id", "42")
                        .header("Idempotency-Key", "idem-001")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(invalidRequest)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("30001"))
                .andExpect(jsonPath("$.fieldErrors.customerEmail").exists())
                .andExpect(jsonPath("$.fieldErrors.shippingAddress").exists())
                .andExpect(jsonPath("$.fieldErrors.items").exists());

        verifyNoInteractions(orderCheckoutService);
    }

    @Test
    void createOrder_shouldReturn400With30002_whenIdempotencyKeyHeaderIsMissing() throws Exception {
        when(orderCheckoutService.checkout(eq(42L), isNull(), any(CreateOrderRequest.class)))
                .thenThrow(new OrderServiceException(OrderErrorCode.MISSING_IDEMPOTENCY_KEY));

        mockMvc.perform(post("/api/v1/orders")
                        .header("X-User-Id", "42")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(validRequest())))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("30002"));
    }

    @Test
    void createOrder_shouldReturn409With30009_whenInsufficientStock() throws Exception {
        when(orderCheckoutService.checkout(eq(42L), eq("idem-stock"), any(CreateOrderRequest.class)))
                .thenThrow(new OrderServiceException(OrderErrorCode.INSUFFICIENT_STOCK, "Insufficient stock for product 1"));

        mockMvc.perform(post("/api/v1/orders")
                        .header("X-User-Id", "42")
                        .header("Idempotency-Key", "idem-stock")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(validRequest())))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("30009"))
                .andExpect(jsonPath("$.errorMessage").value("Insufficient stock for product 1"));
    }

    @Test
    void getOrderById_shouldReturn403With30005_whenUserDoesNotOwnOrder() throws Exception {
        when(orderCheckoutService.getOrderById(eq(99L), any(OrderUserPrincipal.class)))
                .thenThrow(new OrderServiceException(OrderErrorCode.FORBIDDEN_ORDER_ACCESS));

        mockMvc.perform(get("/api/v1/orders/99")
                        .header("X-User-Id", "42")
                        .header("X-User-Role", "CUSTOMER"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.errorCode").value("30005"));
    }

    @Test
    void getMyOrders_shouldReturn200WithUserOrders() throws Exception {
        when(orderCheckoutService.getMyOrders(any(OrderUserPrincipal.class)))
                .thenReturn(List.of(sampleOrderResponse(10L, 42L)));

        mockMvc.perform(get("/api/v1/orders")
                        .header("X-User-Id", "42"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].orderId").value(10));

        verify(orderCheckoutService).getMyOrders(
                new OrderUserPrincipal(42L, "local-user-42@orderflow.local", "CUSTOMER")
        );
    }
    
    @Test
    void cancelOrder_shouldReturn200WithCancelledStatus_whenOwnerCancels() throws Exception {
        OrderResponse cancelled = new OrderResponse(
                10L,
                "ORD-REF-10",
                42L,
                "customer@orderflow.com",
                "123 Banjara Hills, Hyderabad",
                new BigDecimal("100.00"),
                OrderStatus.CANCELLED,
                List.of(new OrderItemResponse(1L, "Keyboard", 2, new BigDecimal("50.00"), new BigDecimal("100.00"))),
                LocalDateTime.now()
        );

        when(orderCheckoutService.cancelOrder(eq(10L), any(OrderUserPrincipal.class)))
                .thenReturn(cancelled);

        mockMvc.perform(post("/api/v1/orders/10/cancel")
                        .header("X-User-Id", "42")
                        .header("X-User-Role", "CUSTOMER"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.orderId").value(10))
                .andExpect(jsonPath("$.orderStatus").value("CANCELLED"));
    }

    @Test
    void cancelOrder_shouldReturn403With30005_whenUserDoesNotOwnOrder() throws Exception {
        when(orderCheckoutService.cancelOrder(eq(99L), any(OrderUserPrincipal.class)))
                .thenThrow(new OrderServiceException(OrderErrorCode.FORBIDDEN_ORDER_ACCESS));

        mockMvc.perform(post("/api/v1/orders/99/cancel")
                        .header("X-User-Id", "42")
                        .header("X-User-Role", "CUSTOMER"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.errorCode").value("30005"));
    }

    @Test
    void cancelOrder_shouldReturn409With30008_whenOrderStateIsNotCancellable() throws Exception {
        when(orderCheckoutService.cancelOrder(eq(10L), any(OrderUserPrincipal.class)))
                .thenThrow(new OrderServiceException(
                        OrderErrorCode.INVALID_ORDER_STATE,
                        "Order 10 in status CANCELLED cannot be cancelled."
                ));

        mockMvc.perform(post("/api/v1/orders/10/cancel")
                        .header("X-User-Id", "42")
                        .header("X-User-Role", "CUSTOMER"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("30008"));
    }

    private CreateOrderRequest validRequest() {
        return new CreateOrderRequest(
                "customer@orderflow.com",
                "123 Banjara Hills, Hyderabad",
                List.of(new OrderItemRequest(1L, 2))
        );
    }

    private OrderResponse sampleOrderResponse(Long orderId, Long userId) {
        return new OrderResponse(
                orderId,
                "ORD-REF-" + orderId,
                userId,
                "customer@orderflow.com",
                "123 Banjara Hills, Hyderabad",
                new BigDecimal("100.00"),
                OrderStatus.CONFIRMED,
                List.of(new OrderItemResponse(1L, "Keyboard", 2, new BigDecimal("50.00"), new BigDecimal("100.00"))),
                LocalDateTime.now()
        );
    }
}