package com.gagan.order.constant;

import lombok.Getter;
import org.springframework.http.HttpStatus;

@Getter
public enum OrderErrorCode {

    INTERNAL_ERROR("30000", "An unexpected internal server error occurred in order-service.", HttpStatus.INTERNAL_SERVER_ERROR),
    VALIDATION_ERROR("30001", "Request validation failed.", HttpStatus.BAD_REQUEST),
    MISSING_IDEMPOTENCY_KEY("30002", "Idempotency-Key header is required.", HttpStatus.BAD_REQUEST),
    ORDER_NOT_FOUND("30003", "Requested order was not found.", HttpStatus.NOT_FOUND),
    ROUTE_NOT_FOUND("30004", "Requested endpoint does not exist.", HttpStatus.NOT_FOUND),
    FORBIDDEN_ORDER_ACCESS("30005", "You do not have permission to access this order.", HttpStatus.FORBIDDEN),
    IDEMPOTENCY_CONFLICT("30006", "Idempotency key reused with a different request payload.", HttpStatus.CONFLICT),
    CHECKOUT_IN_PROGRESS("30007", "A checkout with this idempotency key is currently processing.", HttpStatus.CONFLICT),
    INVALID_ORDER_STATE("30008", "Order cannot transition from its current state.", HttpStatus.CONFLICT),
    INSUFFICIENT_STOCK("30009", "Insufficient stock available for one or more items.", HttpStatus.CONFLICT),
    CATALOG_SERVICE_UNAVAILABLE("30010", "Catalog service is currently unavailable.", HttpStatus.SERVICE_UNAVAILABLE),
    UNAUTHORIZED("30011", "Authentication token is missing, expired, or invalid.", HttpStatus.UNAUTHORIZED);

    private final String errorCode;
    private final String errorMessage;
    private final HttpStatus httpStatus;

    OrderErrorCode(String errorCode, String errorMessage, HttpStatus httpStatus) {
        this.errorCode = errorCode;
        this.errorMessage = errorMessage;
        this.httpStatus = httpStatus;
    }
}