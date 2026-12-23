package com.gagan.order.mapper;

import com.gagan.order.dto.OrderItemResponse;
import com.gagan.order.dto.OrderResponse;
import com.gagan.order.entity.Order;
import com.gagan.order.entity.OrderItem;
import org.springframework.stereotype.Component;

import java.util.List;

@Component
public class OrderMapper {

    public OrderResponse toOrderResponse(Order order) {
        List<OrderItemResponse> itemResponses = order.getItems().stream()
                .map(this::toOrderItemResponse)
                .toList();

        return new OrderResponse(
                order.getId(),
                order.getOrderReference(),
                order.getUserId(),
                order.getCustomerEmail(),
                order.getShippingAddress(),
                order.getTotalAmount(),
                order.getOrderStatus(),
                itemResponses,
                order.getCreatedAt()
        );
    }

    private OrderItemResponse toOrderItemResponse(OrderItem item) {
        return new OrderItemResponse(
                item.getProductId(),
                item.getProductName(),
                item.getQuantity(),
                item.getUnitPrice(),
                item.getSubtotal()
        );
    }
}