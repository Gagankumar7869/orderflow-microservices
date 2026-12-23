package com.gagan.order.service;

import com.gagan.order.client.CatalogClient;
import com.gagan.order.client.dto.CatalogProductResponse;
import com.gagan.order.client.exception.CatalogStockConflictException;
import com.gagan.order.client.exception.CatalogUnavailableException;
import com.gagan.order.constant.OrderErrorCode;
import com.gagan.order.dto.CreateOrderRequest;
import com.gagan.order.dto.OrderItemRequest;
import com.gagan.order.dto.OrderResponse;
import com.gagan.order.entity.Order;
import com.gagan.order.entity.OrderItem;
import com.gagan.order.enums.OrderStatus;
import com.gagan.order.exception.OrderServiceException;
import com.gagan.order.idempotency.IdempotencyResult;
import com.gagan.order.idempotency.IdempotencyService;
import com.gagan.order.idempotency.RequestHasher;
import com.gagan.order.mapper.OrderMapper;
import com.gagan.order.security.OrderUserPrincipal;
import com.gagan.order.service.OrderCheckoutService.CheckoutOutcome;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class OrderCheckoutServiceTest {

    @Mock
    private IdempotencyService idempotencyService;

    @Mock
    private RequestHasher requestHasher;

    @Mock
    private CatalogClient catalogClient;

    @Mock
    private OrderPersistenceService orderPersistenceService;

    private OrderCheckoutService checkoutService;

    private static final Long USER_ID = 101L;
    private static final String IDEMPOTENCY_KEY = "idem-key-001";
    private static final String ORDER_REF = "ORD-TEST-REF-1";
    private static final Long CLAIM_ID = 55L;

    @BeforeEach
    void setUp() {
        checkoutService = new OrderCheckoutService(
                idempotencyService,
                requestHasher,
                catalogClient,
                orderPersistenceService,
                new OrderMapper()
        );
    }

    @Test
    void checkout_shouldReserveInSortedOrderPersistPendingConfirmStockAndMarkCompleted() {
        
    	
        CreateOrderRequest request = new CreateOrderRequest(
                "  User@Example.COM ",
                " 123   Main St ",
                List.of(new OrderItemRequest(20L, 1), new OrderItemRequest(10L, 2))
        );

        CatalogProductResponse p10 = new CatalogProductResponse(10L, "Keyboard", new BigDecimal("50.00"), 10, true);
        CatalogProductResponse p20 = new CatalogProductResponse(20L, "Mouse", new BigDecimal("25.00"), 10, true);

        when(idempotencyService.claimOrRetrieve(USER_ID, IDEMPOTENCY_KEY, request))
                .thenReturn(new IdempotencyResult(IdempotencyResult.Outcome.NEW_CLAIM, CLAIM_ID, ORDER_REF, null, null));
        when(requestHasher.hash(request)).thenReturn("a".repeat(64));
        when(catalogClient.reserveStock(10L, ORDER_REF, 2)).thenReturn(p10);
        when(catalogClient.reserveStock(20L, ORDER_REF, 1)).thenReturn(p20);
        when(catalogClient.confirmStock(10L, ORDER_REF)).thenReturn(p10);
        when(catalogClient.confirmStock(20L, ORDER_REF)).thenReturn(p20);

        Order pending = buildOrder(999L, USER_ID, ORDER_REF, new BigDecimal("125.00"), OrderStatus.PENDING);
        Order confirmed = buildOrder(999L, USER_ID, ORDER_REF, new BigDecimal("125.00"), OrderStatus.CONFIRMED);

        when(orderPersistenceService.createPendingOrder(
                eq(USER_ID), eq(ORDER_REF), eq(IDEMPOTENCY_KEY), eq("a".repeat(64)),
                eq("user@example.com"), eq("123 Main St"), anyList()
        )).thenReturn(pending);
        when(orderPersistenceService.markOrderConfirmed(999L)).thenReturn(confirmed);

        CheckoutOutcome outcome = checkoutService.checkout(USER_ID, IDEMPOTENCY_KEY, request);

        assertThat(outcome.replayed()).isFalse();
        assertThat(outcome.order().orderId()).isEqualTo(999L);
        assertThat(outcome.order().orderStatus()).isEqualTo(OrderStatus.CONFIRMED);
        assertThat(outcome.order().totalAmount()).isEqualByComparingTo("125.00");

        InOrder order = inOrder(catalogClient, orderPersistenceService, idempotencyService);
        order.verify(catalogClient).reserveStock(10L, ORDER_REF, 2);
        order.verify(catalogClient).reserveStock(20L, ORDER_REF, 1);
        order.verify(orderPersistenceService).createPendingOrder(
                eq(USER_ID), eq(ORDER_REF), eq(IDEMPOTENCY_KEY), eq("a".repeat(64)),
                eq("user@example.com"), eq("123 Main St"), anyList()
        );
        order.verify(catalogClient).confirmStock(10L, ORDER_REF);
        order.verify(catalogClient).confirmStock(20L, ORDER_REF);
        order.verify(orderPersistenceService).markOrderConfirmed(999L);
        order.verify(idempotencyService).markCompleted(CLAIM_ID, 999L);

        verify(catalogClient, never()).releaseStock(any(), any());
        verify(catalogClient, never()).cancelConfirmedStock(any(), any());
    }

    @Test
    void checkout_shouldReturnReplayedOrderWithoutCallingCatalog_whenAlreadyCompleted() {
        CreateOrderRequest request = singleItemRequest(10L, 1);
        Order existing = buildOrder(777L, USER_ID, ORDER_REF, new BigDecimal("50.00"), OrderStatus.CONFIRMED);

        when(idempotencyService.claimOrRetrieve(USER_ID, IDEMPOTENCY_KEY, request))
                .thenReturn(new IdempotencyResult(IdempotencyResult.Outcome.EXISTING_COMPLETED, CLAIM_ID, ORDER_REF, 777L, null));
        when(orderPersistenceService.getOrderWithItems(777L)).thenReturn(existing);

        CheckoutOutcome outcome = checkoutService.checkout(USER_ID, IDEMPOTENCY_KEY, request);

        assertThat(outcome.replayed()).isTrue();
        assertThat(outcome.order().orderId()).isEqualTo(777L);
        verifyNoInteractions(catalogClient);
        verify(orderPersistenceService, never()).createPendingOrder(any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void checkout_shouldThrowPreviousErrorWithoutCallingCatalog_whenExistingClaimFailed() {
        CreateOrderRequest request = singleItemRequest(10L, 1);

        when(idempotencyService.claimOrRetrieve(USER_ID, IDEMPOTENCY_KEY, request))
                .thenReturn(new IdempotencyResult(
                        IdempotencyResult.Outcome.EXISTING_FAILED,
                        CLAIM_ID,
                        ORDER_REF,
                        null,
                        OrderErrorCode.INSUFFICIENT_STOCK.getErrorCode()
                ));

        assertThatThrownBy(() -> checkoutService.checkout(USER_ID, IDEMPOTENCY_KEY, request))
                .isInstanceOf(OrderServiceException.class)
                .extracting(ex -> ((OrderServiceException) ex).getErrorCode())
                .isEqualTo(OrderErrorCode.INSUFFICIENT_STOCK);

        verifyNoInteractions(catalogClient);
    }

    @Test
    void checkout_shouldCompensateFirstItemAndMarkFailed_whenSecondItemHasStockConflict() {
        CreateOrderRequest request = new CreateOrderRequest(
                "user@example.com",
                "123 Main St",
                List.of(new OrderItemRequest(10L, 1), new OrderItemRequest(20L, 5))
        );

        CatalogProductResponse p10 = new CatalogProductResponse(10L, "Keyboard", new BigDecimal("50.00"), 10, true);

        when(idempotencyService.claimOrRetrieve(USER_ID, IDEMPOTENCY_KEY, request))
                .thenReturn(new IdempotencyResult(IdempotencyResult.Outcome.NEW_CLAIM, CLAIM_ID, ORDER_REF, null, null));
        when(requestHasher.hash(request)).thenReturn("b".repeat(64));
        when(catalogClient.reserveStock(10L, ORDER_REF, 1)).thenReturn(p10);
        when(catalogClient.reserveStock(20L, ORDER_REF, 5))
                .thenThrow(new CatalogStockConflictException("Insufficient stock for product 20"));

        assertThatThrownBy(() -> checkoutService.checkout(USER_ID, IDEMPOTENCY_KEY, request))
                .isInstanceOf(OrderServiceException.class)
                .extracting(ex -> ((OrderServiceException) ex).getErrorCode())
                .isEqualTo(OrderErrorCode.INSUFFICIENT_STOCK);

        verify(catalogClient).releaseStock(10L, ORDER_REF);
        verify(catalogClient, never()).releaseStock(20L, ORDER_REF);
        verify(idempotencyService).markFailed(CLAIM_ID, OrderErrorCode.INSUFFICIENT_STOCK.getErrorCode());
        verify(orderPersistenceService, never()).createPendingOrder(any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void checkout_shouldCompensateIndeterminateProductAndPreviousItemsInReverseOrder_onTimeout() {
        CreateOrderRequest request = new CreateOrderRequest(
                "user@example.com",
                "123 Main St",
                List.of(new OrderItemRequest(10L, 1), new OrderItemRequest(20L, 1))
        );

        CatalogProductResponse p10 = new CatalogProductResponse(10L, "Keyboard", new BigDecimal("50.00"), 10, true);

        when(idempotencyService.claimOrRetrieve(USER_ID, IDEMPOTENCY_KEY, request))
                .thenReturn(new IdempotencyResult(IdempotencyResult.Outcome.NEW_CLAIM, CLAIM_ID, ORDER_REF, null, null));
        when(requestHasher.hash(request)).thenReturn("c".repeat(64));
        when(catalogClient.reserveStock(10L, ORDER_REF, 1)).thenReturn(p10);
        when(catalogClient.reserveStock(20L, ORDER_REF, 1))
                .thenThrow(new CatalogUnavailableException("Read timed out", true, new RuntimeException("timeout")));

        assertThatThrownBy(() -> checkoutService.checkout(USER_ID, IDEMPOTENCY_KEY, request))
                .isInstanceOf(OrderServiceException.class)
                .extracting(ex -> ((OrderServiceException) ex).getErrorCode())
                .isEqualTo(OrderErrorCode.CATALOG_SERVICE_UNAVAILABLE);

        InOrder reverseCompensation = inOrder(catalogClient);
        reverseCompensation.verify(catalogClient).releaseStock(20L, ORDER_REF);
        reverseCompensation.verify(catalogClient).releaseStock(10L, ORDER_REF);
        verify(idempotencyService).markFailed(CLAIM_ID, OrderErrorCode.CATALOG_SERVICE_UNAVAILABLE.getErrorCode());
    }

    @Test
    void checkout_shouldCompensateAllReservedStock_whenLocalPersistenceFails() {
        CreateOrderRequest request = singleItemRequest(10L, 2);
        CatalogProductResponse p10 = new CatalogProductResponse(10L, "Keyboard", new BigDecimal("50.00"), 10, true);

        when(idempotencyService.claimOrRetrieve(USER_ID, IDEMPOTENCY_KEY, request))
                .thenReturn(new IdempotencyResult(IdempotencyResult.Outcome.NEW_CLAIM, CLAIM_ID, ORDER_REF, null, null));
        when(requestHasher.hash(request)).thenReturn("d".repeat(64));
        when(catalogClient.reserveStock(10L, ORDER_REF, 2)).thenReturn(p10);
        when(orderPersistenceService.createPendingOrder(any(), any(), any(), any(), any(), any(), any()))
                .thenThrow(new RuntimeException("DB connection lost"));

        assertThatThrownBy(() -> checkoutService.checkout(USER_ID, IDEMPOTENCY_KEY, request))
                .isInstanceOf(OrderServiceException.class)
                .extracting(ex -> ((OrderServiceException) ex).getErrorCode())
                .isEqualTo(OrderErrorCode.INTERNAL_ERROR);

        verify(catalogClient).releaseStock(10L, ORDER_REF);
        verify(orderPersistenceService, never()).markOrderCancelled(any());
        verify(idempotencyService).markFailed(CLAIM_ID, OrderErrorCode.INTERNAL_ERROR.getErrorCode());
    }

    @Test
    void checkout_shouldCompensateUnconfirmedAndConfirmedItemsAndCancelPendingOrder_whenConfirmFailsPartway() {
        CreateOrderRequest request = new CreateOrderRequest(
                "user@example.com",
                "123 Main St",
                List.of(new OrderItemRequest(10L, 1), new OrderItemRequest(20L, 1))
        );

        CatalogProductResponse p10 = new CatalogProductResponse(10L, "Keyboard", new BigDecimal("50.00"), 10, true);
        CatalogProductResponse p20 = new CatalogProductResponse(20L, "Mouse", new BigDecimal("25.00"), 10, true);
        Order pending = buildOrder(888L, USER_ID, ORDER_REF, new BigDecimal("75.00"), OrderStatus.PENDING);

        when(idempotencyService.claimOrRetrieve(USER_ID, IDEMPOTENCY_KEY, request))
                .thenReturn(new IdempotencyResult(IdempotencyResult.Outcome.NEW_CLAIM, CLAIM_ID, ORDER_REF, null, null));
        when(requestHasher.hash(request)).thenReturn("e".repeat(64));
        when(catalogClient.reserveStock(10L, ORDER_REF, 1)).thenReturn(p10);
        when(catalogClient.reserveStock(20L, ORDER_REF, 1)).thenReturn(p20);
        when(orderPersistenceService.createPendingOrder(any(), any(), any(), any(), any(), any(), any()))
                .thenReturn(pending);
        when(catalogClient.confirmStock(10L, ORDER_REF)).thenReturn(p10);
        when(catalogClient.confirmStock(20L, ORDER_REF))
                .thenThrow(new CatalogStockConflictException("Catalog stock state conflict during confirm-stock for product 20"));

        assertThatThrownBy(() -> checkoutService.checkout(USER_ID, IDEMPOTENCY_KEY, request))
                .isInstanceOf(OrderServiceException.class)
                .extracting(ex -> ((OrderServiceException) ex).getErrorCode())
                .isEqualTo(OrderErrorCode.INSUFFICIENT_STOCK);

        InOrder compensation = inOrder(catalogClient, orderPersistenceService, idempotencyService);
        compensation.verify(catalogClient).releaseStock(20L, ORDER_REF);
        compensation.verify(catalogClient).cancelConfirmedStock(10L, ORDER_REF);
        compensation.verify(orderPersistenceService).markOrderCancelled(888L);
        compensation.verify(idempotencyService).markFailed(CLAIM_ID, OrderErrorCode.INSUFFICIENT_STOCK.getErrorCode());

        verify(orderPersistenceService, never()).markOrderConfirmed(any());
    }

    @Test
    void cancelOrder_shouldRestockConfirmedItemsInSortedOrderAndMarkCancelled() {
        Order confirmedOrder = buildMultiItemOrder(500L, USER_ID, ORDER_REF, OrderStatus.CONFIRMED);
        Order cancelledOrder = buildMultiItemOrder(500L, USER_ID, ORDER_REF, OrderStatus.CANCELLED);

        when(orderPersistenceService.getOrderWithItems(500L)).thenReturn(confirmedOrder);
        when(orderPersistenceService.markOrderCancelled(500L)).thenReturn(cancelledOrder);

        OrderUserPrincipal owner = new OrderUserPrincipal(USER_ID, "user@example.com", "CUSTOMER");
        OrderResponse response = checkoutService.cancelOrder(500L, owner);

        assertThat(response.orderId()).isEqualTo(500L);
        assertThat(response.orderStatus()).isEqualTo(OrderStatus.CANCELLED);

        InOrder cancelFlow = inOrder(catalogClient, orderPersistenceService);
        cancelFlow.verify(catalogClient).cancelConfirmedStock(10L, ORDER_REF);
        cancelFlow.verify(catalogClient).cancelConfirmedStock(20L, ORDER_REF);
        cancelFlow.verify(orderPersistenceService).markOrderCancelled(500L);
        verify(catalogClient, never()).releaseStock(any(), any());
    }

    @Test
    void cancelOrder_shouldReleaseReservedStockAndMarkCancelled_whenOrderIsPending() {
        Order pendingOrder = buildOrder(501L, USER_ID, ORDER_REF, new BigDecimal("50.00"), OrderStatus.PENDING);
        Order cancelledOrder = buildOrder(501L, USER_ID, ORDER_REF, new BigDecimal("50.00"), OrderStatus.CANCELLED);

        when(orderPersistenceService.getOrderWithItems(501L)).thenReturn(pendingOrder);
        when(orderPersistenceService.markOrderCancelled(501L)).thenReturn(cancelledOrder);

        OrderUserPrincipal owner = new OrderUserPrincipal(USER_ID, "user@example.com", "CUSTOMER");
        OrderResponse response = checkoutService.cancelOrder(501L, owner);

        assertThat(response.orderStatus()).isEqualTo(OrderStatus.CANCELLED);
        verify(catalogClient).releaseStock(10L, ORDER_REF);
        verify(catalogClient, never()).cancelConfirmedStock(any(), any());
        verify(orderPersistenceService).markOrderCancelled(501L);
    }

    @Test
    void cancelOrder_shouldThrowInvalidOrderState_whenOrderIsAlreadyCancelled() {
        Order alreadyCancelled = buildOrder(502L, USER_ID, ORDER_REF, new BigDecimal("50.00"), OrderStatus.CANCELLED);
        when(orderPersistenceService.getOrderWithItems(502L)).thenReturn(alreadyCancelled);

        OrderUserPrincipal owner = new OrderUserPrincipal(USER_ID, "user@example.com", "CUSTOMER");

        assertThatThrownBy(() -> checkoutService.cancelOrder(502L, owner))
                .isInstanceOf(OrderServiceException.class)
                .extracting(ex -> ((OrderServiceException) ex).getErrorCode())
                .isEqualTo(OrderErrorCode.INVALID_ORDER_STATE);

        verifyNoInteractions(catalogClient);
        verify(orderPersistenceService, never()).markOrderCancelled(any());
    }

    @Test
    void cancelOrder_shouldThrowForbidden_whenUserDoesNotOwnOrder() {
        Order confirmedOrder = buildOrder(503L, USER_ID, ORDER_REF, new BigDecimal("50.00"), OrderStatus.CONFIRMED);
        when(orderPersistenceService.getOrderWithItems(503L)).thenReturn(confirmedOrder);

        OrderUserPrincipal otherUser = new OrderUserPrincipal(999L, "other@example.com", "CUSTOMER");

        assertThatThrownBy(() -> checkoutService.cancelOrder(503L, otherUser))
                .isInstanceOf(OrderServiceException.class)
                .extracting(ex -> ((OrderServiceException) ex).getErrorCode())
                .isEqualTo(OrderErrorCode.FORBIDDEN_ORDER_ACCESS);

        verifyNoInteractions(catalogClient);
        verify(orderPersistenceService, never()).markOrderCancelled(any());
    }

    @Test
    void cancelOrder_shouldNotMarkOrderCancelled_whenCatalogRestockFails() {
        Order confirmedOrder = buildOrder(504L, USER_ID, ORDER_REF, new BigDecimal("50.00"), OrderStatus.CONFIRMED);
        when(orderPersistenceService.getOrderWithItems(504L)).thenReturn(confirmedOrder);
        when(catalogClient.cancelConfirmedStock(10L, ORDER_REF))
                .thenThrow(new CatalogUnavailableException("Catalog unreachable", true, new RuntimeException("timeout")));

        OrderUserPrincipal owner = new OrderUserPrincipal(USER_ID, "user@example.com", "CUSTOMER");

        assertThatThrownBy(() -> checkoutService.cancelOrder(504L, owner))
                .isInstanceOf(OrderServiceException.class)
                .extracting(ex -> ((OrderServiceException) ex).getErrorCode())
                .isEqualTo(OrderErrorCode.CATALOG_SERVICE_UNAVAILABLE);

        verify(orderPersistenceService, never()).markOrderCancelled(any());
    }

    @Test
    void getOrderById_shouldRejectNonOwnerNonAdminWithForbidden() {
        Order order = buildOrder(500L, USER_ID, ORDER_REF, new BigDecimal("50.00"), OrderStatus.CONFIRMED);
        when(orderPersistenceService.getOrderWithItems(500L)).thenReturn(order);

        OrderUserPrincipal otherUser = new OrderUserPrincipal(999L, "other@example.com", "USER");
        OrderUserPrincipal adminUser = new OrderUserPrincipal(1L, "admin@example.com", "ADMIN");

        assertThatThrownBy(() -> checkoutService.getOrderById(500L, otherUser))
                .isInstanceOf(OrderServiceException.class)
                .extracting(ex -> ((OrderServiceException) ex).getErrorCode())
                .isEqualTo(OrderErrorCode.FORBIDDEN_ORDER_ACCESS);

        OrderResponse adminResponse = checkoutService.getOrderById(500L, adminUser);
        assertThat(adminResponse.orderId()).isEqualTo(500L);
    }

    private CreateOrderRequest singleItemRequest(Long productId, int qty) {
        return new CreateOrderRequest(
                "user@example.com",
                "123 Main St",
                List.of(new OrderItemRequest(productId, qty))
        );
    }

    private Order buildOrder(Long id, Long userId, String orderRef, BigDecimal total, OrderStatus status) {
        Order order = Order.builder()
                .id(id)
                .orderReference(orderRef)
                .userId(userId)
                .idempotencyKey(IDEMPOTENCY_KEY)
                .requestHash("a".repeat(64))
                .customerEmail("user@example.com")
                .shippingAddress("123 Main St")
                .totalAmount(total)
                .orderStatus(status)
                .createdAt(LocalDateTime.now())
                .build();

        OrderItem item = OrderItem.builder()
                .productId(10L)
                .productName("Keyboard")
                .quantity(1)
                .unitPrice(total)
                .subtotal(total)
                .build();
        order.addItem(item);
        return order;
    }

    private Order buildMultiItemOrder(Long id, Long userId, String orderRef, OrderStatus status) {
        Order order = Order.builder()
                .id(id)
                .orderReference(orderRef)
                .userId(userId)
                .idempotencyKey(IDEMPOTENCY_KEY)
                .requestHash("a".repeat(64))
                .customerEmail("user@example.com")
                .shippingAddress("123 Main St")
                .totalAmount(new BigDecimal("75.00"))
                .orderStatus(status)
                .createdAt(LocalDateTime.now())
                .build();

        
        order.addItem(OrderItem.builder()
                .productId(20L)
                .productName("Mouse")
                .quantity(1)
                .unitPrice(new BigDecimal("25.00"))
                .subtotal(new BigDecimal("25.00"))
                .build());
        order.addItem(OrderItem.builder()
                .productId(10L)
                .productName("Keyboard")
                .quantity(1)
                .unitPrice(new BigDecimal("50.00"))
                .subtotal(new BigDecimal("50.00"))
                .build());
        return order;
    }
}