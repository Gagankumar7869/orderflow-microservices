package com.gagan.order.service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import org.springframework.stereotype.Service;

import com.gagan.order.client.CatalogClient;
import com.gagan.order.client.dto.CatalogProductResponse;
import com.gagan.order.client.exception.CatalogBadRequestException;
import com.gagan.order.client.exception.CatalogProductNotFoundException;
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
import com.gagan.order.service.OrderPersistenceService.ReservedLineItem;

import lombok.extern.slf4j.Slf4j;

@Slf4j
@Service
public class OrderCheckoutService {

    private final IdempotencyService idempotencyService;
    private final RequestHasher requestHasher;
    private final CatalogClient catalogClient;
    private final OrderPersistenceService orderPersistenceService;
    private final OrderMapper orderMapper;

    public OrderCheckoutService(
            IdempotencyService idempotencyService,
            RequestHasher requestHasher,
            CatalogClient catalogClient,
            OrderPersistenceService orderPersistenceService,
            OrderMapper orderMapper
    ) {
        this.idempotencyService = idempotencyService;
        this.requestHasher = requestHasher;
        this.catalogClient = catalogClient;
        this.orderPersistenceService = orderPersistenceService;
        this.orderMapper = orderMapper;
    }

    public record CheckoutOutcome(OrderResponse order, boolean replayed) {}

    public CheckoutOutcome checkout(Long userId, String idempotencyKey, CreateOrderRequest request) {
        IdempotencyResult claim = idempotencyService.claimOrRetrieve(userId, idempotencyKey, request);

        if (claim.outcome() == IdempotencyResult.Outcome.EXISTING_COMPLETED) {
            Order existing = orderPersistenceService.getOrderWithItems(claim.orderId());
            return new CheckoutOutcome(orderMapper.toOrderResponse(existing), true);
        }

        if (claim.outcome() == IdempotencyResult.Outcome.EXISTING_FAILED) {
            OrderErrorCode previousError = resolveErrorCode(claim.errorCode());
            throw new OrderServiceException(
                    previousError,
                    "Previous checkout attempt for this Idempotency-Key failed (" + previousError.getErrorCode() + "). Use a new Idempotency-Key to retry."
            );
        }

        String orderReference = claim.orderReference();
        String normalizedKey = idempotencyKey.trim();
        String requestHash = requestHasher.hash(request);

        List<OrderItemRequest> sortedItems = request.items().stream()
                .sorted(Comparator.comparing(OrderItemRequest::productId))
                .toList();

        List<Long> reservedProductIds = new ArrayList<>();
        Set<Long> confirmedProductIds = new LinkedHashSet<>();
        List<ReservedLineItem> reservedItems = new ArrayList<>();
        Order pendingOrder = null;

        try {
            for (OrderItemRequest item : sortedItems) {
                try {
                    CatalogProductResponse product = catalogClient.reserveStock(
                            item.productId(), orderReference, item.quantity()
                    );
                    reservedProductIds.add(item.productId());
                    reservedItems.add(new ReservedLineItem(product, item.quantity()));
                } catch (CatalogUnavailableException ex) {
                    if (ex.isIndeterminate()) {
                        reservedProductIds.add(item.productId());
                    }
                    throw ex;
                }
            }

            
            
            pendingOrder = orderPersistenceService.createPendingOrder(
                    userId,
                    orderReference,
                    normalizedKey,
                    requestHash,
                    request.customerEmail().trim().toLowerCase(Locale.ROOT),
                    request.shippingAddress().trim().replaceAll("\\s+", " "),
                    reservedItems
            );

            
            for (OrderItemRequest item : sortedItems) {
                try {
                    catalogClient.confirmStock(item.productId(), orderReference);
                    confirmedProductIds.add(item.productId());
                } catch (CatalogUnavailableException ex) {
                    if (ex.isIndeterminate()) {
                        confirmedProductIds.add(item.productId());
                    }
                    throw ex;
                }
            }

           
            Order confirmedOrder = orderPersistenceService.markOrderConfirmed(pendingOrder.getId());
            idempotencyService.markCompleted(claim.recordId(), confirmedOrder.getId());
            return new CheckoutOutcome(orderMapper.toOrderResponse(confirmedOrder), false);

        } catch (Exception ex) {
            compensateCheckout(reservedProductIds, confirmedProductIds, pendingOrder, orderReference);
            OrderServiceException mapped = mapCheckoutException(ex);
            idempotencyService.markFailed(claim.recordId(), mapped.getErrorCode().getErrorCode());
            throw mapped;
        }
    }

    public OrderResponse cancelOrder(Long orderId, OrderUserPrincipal principal) {
        Order order = orderPersistenceService.getOrderWithItems(orderId);
        enforceOrderAccess(order, principal);

        if (!order.isCancellable()) {
            throw new OrderServiceException(
                    OrderErrorCode.INVALID_ORDER_STATE,
                    "Order " + orderId + " in status " + order.getOrderStatus() + " cannot be cancelled."
            );
        }

        List<OrderItem> sortedItems = order.getItems().stream()
                .sorted(Comparator.comparing(OrderItem::getProductId))
                .toList();

        boolean isConfirmed = order.getOrderStatus() == OrderStatus.CONFIRMED;

        try {
            for (OrderItem item : sortedItems) {
                if (isConfirmed) {
                    catalogClient.cancelConfirmedStock(item.getProductId(), order.getOrderReference());
                } else {
                    catalogClient.releaseStock(item.getProductId(), order.getOrderReference());
                }
            }
        } catch (Exception ex) {
            throw mapCheckoutException(ex);
        }

        Order cancelledOrder = orderPersistenceService.markOrderCancelled(orderId);
        log.info("Cancelled orderId={}, orderRef={} and restored stock for {} item(s)",
                orderId, order.getOrderReference(), sortedItems.size());
        return orderMapper.toOrderResponse(cancelledOrder);
    }

    public OrderResponse getOrderById(Long orderId, OrderUserPrincipal principal) {
        Order order = orderPersistenceService.getOrderWithItems(orderId);
        enforceOrderAccess(order, principal);
        return orderMapper.toOrderResponse(order);
    }

    public List<OrderResponse> getMyOrders(OrderUserPrincipal principal) {
        return orderPersistenceService.getUserOrders(principal.userId()).stream()
                .map(orderMapper::toOrderResponse)
                .toList();
    }

    private void enforceOrderAccess(Order order, OrderUserPrincipal principal) {
        boolean isOwner = order.getUserId().equals(principal.userId());
        boolean isAdmin = "ADMIN".equalsIgnoreCase(principal.role())
                || "ROLE_ADMIN".equalsIgnoreCase(principal.role());

        if (!isOwner && !isAdmin) {
            throw new OrderServiceException(OrderErrorCode.FORBIDDEN_ORDER_ACCESS);
        }
    }

    private void compensateCheckout(
            List<Long> reservedProductIds,
            Set<Long> confirmedProductIds,
            Order pendingOrder,
            String orderReference
    ) {
        for (int i = reservedProductIds.size() - 1; i >= 0; i--) {
            Long productId = reservedProductIds.get(i);
            try {
                if (confirmedProductIds.contains(productId)) {
                    catalogClient.cancelConfirmedStock(productId, orderReference);
                    log.info("Compensated confirmed stock for productId={}, orderRef={}", productId, orderReference);
                } else {
                    catalogClient.releaseStock(productId, orderReference);
                    log.info("Compensated stock reservation for productId={}, orderRef={}", productId, orderReference);
                }
            } catch (Exception releaseEx) {
                log.error("Failed to compensate stock for productId={}, orderRef={}",
                        productId, orderReference, releaseEx);
            }
        }

        if (pendingOrder != null) {
            try {
                orderPersistenceService.markOrderCancelled(pendingOrder.getId());
                log.info("Marked pending orderId={} as CANCELLED after checkout failure", pendingOrder.getId());
            } catch (Exception cancelEx) {
                log.error("Failed to mark pending orderId={} as CANCELLED during compensation",
                        pendingOrder.getId(), cancelEx);
            }
        }
    }

    private OrderServiceException mapCheckoutException(Exception ex) {
        if (ex instanceof OrderServiceException ose) {
            return ose;
        }
        if (ex instanceof CatalogStockConflictException) {
            return new OrderServiceException(OrderErrorCode.INSUFFICIENT_STOCK, ex.getMessage());
        }
        if (ex instanceof CatalogProductNotFoundException) {
            return new OrderServiceException(OrderErrorCode.VALIDATION_ERROR, ex.getMessage());
        }
        if (ex instanceof CatalogBadRequestException) {
            return new OrderServiceException(OrderErrorCode.VALIDATION_ERROR, ex.getMessage());
        }
        if (ex instanceof CatalogUnavailableException) {
            return new OrderServiceException(OrderErrorCode.CATALOG_SERVICE_UNAVAILABLE, ex.getMessage());
        }
        log.error("Unexpected failure during order operation", ex);
        return new OrderServiceException(OrderErrorCode.INTERNAL_ERROR);
    }

    private OrderErrorCode resolveErrorCode(String code) {
        if (code != null) {
            for (OrderErrorCode value : OrderErrorCode.values()) {
                if (value.getErrorCode().equals(code)) {
                    return value;
                }
            }
        }
        return OrderErrorCode.INTERNAL_ERROR;
    }
}