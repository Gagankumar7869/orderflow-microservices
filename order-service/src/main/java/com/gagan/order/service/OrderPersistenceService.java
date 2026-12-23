package com.gagan.order.service;

import com.gagan.order.client.dto.CatalogProductResponse;
import com.gagan.order.constant.OrderErrorCode;
import com.gagan.order.entity.Order;
import com.gagan.order.entity.OrderItem;
import com.gagan.order.enums.OrderStatus;
import com.gagan.order.exception.OrderServiceException;
import com.gagan.order.repository.OrderRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.List;

@Service
public class OrderPersistenceService {

    private final OrderRepository orderRepository;

    public OrderPersistenceService(OrderRepository orderRepository) {
        this.orderRepository = orderRepository;
    }

    public record ReservedLineItem(CatalogProductResponse product, int quantity) {}

    @Transactional
    public Order createPendingOrder(
            Long userId,
            String orderReference,
            String idempotencyKey,
            String requestHash,
            String customerEmail,
            String shippingAddress,
            List<ReservedLineItem> reservedItems
    ) {
        BigDecimal totalAmount = BigDecimal.ZERO;

        Order order = Order.builder()
                .orderReference(orderReference)
                .userId(userId)
                .idempotencyKey(idempotencyKey)
                .requestHash(requestHash)
                .customerEmail(customerEmail)
                .shippingAddress(shippingAddress)
                .orderStatus(OrderStatus.PENDING)
                .totalAmount(BigDecimal.ZERO)
                .build();

        for (ReservedLineItem line : reservedItems) {
            BigDecimal unitPrice = line.product().price();
            BigDecimal subtotal = unitPrice.multiply(BigDecimal.valueOf(line.quantity()));
            totalAmount = totalAmount.add(subtotal);

            OrderItem item = OrderItem.builder()
                    .productId(line.product().productId())
                    .productName(line.product().productName())
                    .quantity(line.quantity())
                    .unitPrice(unitPrice)
                    .subtotal(subtotal)
                    .build();

            order.addItem(item);
        }

        order.setTotalAmount(totalAmount);
        return orderRepository.saveAndFlush(order);
    }

    @Transactional
    public Order markOrderConfirmed(Long orderId) {
        Order order = orderRepository.findWithItemsById(orderId)
                .orElseThrow(() -> new OrderServiceException(OrderErrorCode.ORDER_NOT_FOUND));
        if (order.getOrderStatus() != OrderStatus.PENDING) {
            throw new OrderServiceException(
                    OrderErrorCode.INVALID_ORDER_STATE,
                    "Order " + orderId + " cannot transition to CONFIRMED from " + order.getOrderStatus()
            );
        }
        order.markConfirmed();
        return orderRepository.saveAndFlush(order);
    }

    @Transactional
    public Order markOrderCancelled(Long orderId) {
        Order order = orderRepository.findWithItemsById(orderId)
                .orElseThrow(() -> new OrderServiceException(OrderErrorCode.ORDER_NOT_FOUND));
        if (!order.isCancellable()) {
            throw new OrderServiceException(
                    OrderErrorCode.INVALID_ORDER_STATE,
                    "Order " + orderId + " in status " + order.getOrderStatus() + " cannot be cancelled."
            );
        }
        order.markCancelled();
        return orderRepository.saveAndFlush(order);
    }

    @Transactional(readOnly = true)
    public Order getOrderWithItems(Long orderId) {
        return orderRepository.findWithItemsById(orderId)
                .orElseThrow(() -> new OrderServiceException(OrderErrorCode.ORDER_NOT_FOUND));
    }

    @Transactional(readOnly = true)
    public List<Order> getUserOrders(Long userId) {
        return orderRepository.findByUserIdOrderByCreatedAtDesc(userId);
    }
}