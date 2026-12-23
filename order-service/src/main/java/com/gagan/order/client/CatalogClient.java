package com.gagan.order.client;

import com.gagan.order.client.dto.CatalogProductResponse;
import com.gagan.order.client.dto.ReleaseStockRequest;
import com.gagan.order.client.dto.ReserveStockRequest;
import com.gagan.order.client.exception.CatalogBadRequestException;
import com.gagan.order.client.exception.CatalogProductNotFoundException;
import com.gagan.order.client.exception.CatalogStockConflictException;
import com.gagan.order.client.exception.CatalogUnavailableException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

@Slf4j
@Component
public class CatalogClient {

    private static final String RESERVE_PATH = "/api/v1/products/{productId}/reserve-stock";
    private static final String RELEASE_PATH = "/api/v1/products/{productId}/release-stock";
    private static final String CONFIRM_PATH = "/api/v1/products/{productId}/confirm-stock";
    private static final String CANCEL_CONFIRMED_PATH = "/api/v1/products/{productId}/cancel-confirmed-stock";

    private final RestClient catalogRestClient;

    public CatalogClient(RestClient catalogRestClient) {
        this.catalogRestClient = catalogRestClient;
    }

    public CatalogProductResponse reserveStock(Long productId, String orderReference, Integer quantity) {
        ReserveStockRequest body = new ReserveStockRequest(orderReference, quantity);
        return executeStockPost("reserve-stock", RESERVE_PATH, productId, orderReference, body);
    }

    public CatalogProductResponse releaseStock(Long productId, String orderReference) {
        ReleaseStockRequest body = new ReleaseStockRequest(orderReference);
        return executeStockPost("release-stock", RELEASE_PATH, productId, orderReference, body);
    }

    public CatalogProductResponse confirmStock(Long productId, String orderReference) {
        ReleaseStockRequest body = new ReleaseStockRequest(orderReference);
        return executeStockPost("confirm-stock", CONFIRM_PATH, productId, orderReference, body);
    }

    public CatalogProductResponse cancelConfirmedStock(Long productId, String orderReference) {
        ReleaseStockRequest body = new ReleaseStockRequest(orderReference);
        return executeStockPost("cancel-confirmed-stock", CANCEL_CONFIRMED_PATH, productId, orderReference, body);
    }

    private CatalogProductResponse executeStockPost(
            String operation, String path, Long productId, String orderReference, Object body) {
        try {
            return catalogRestClient.post()
                    .uri(path, productId)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(body)
                    .retrieve()
                    .body(CatalogProductResponse.class);
        } catch (RestClientResponseException ex) {
            throw mapHttpError(operation, productId, orderReference, ex);
        } catch (ResourceAccessException ex) {
            log.error("Network/timeout calling catalog {} for productId={}, orderRef={}",
                    operation, productId, orderReference, ex);
            throw new CatalogUnavailableException(
                    "Catalog service timed out or was unreachable during " + operation, true, ex);
        }
    }

    private RuntimeException mapHttpError(
            String operation, Long productId, String orderReference, RestClientResponseException ex) {

        HttpStatusCode status = ex.getStatusCode();
        int code = status.value();
        String responseBody = ex.getResponseBodyAsString();

        log.warn("Catalog {} failed with HTTP {} for productId={}, orderRef={}, body={}",
                operation, code, productId, orderReference, responseBody);

        if (code == 400) {
            return new CatalogBadRequestException("Invalid catalog request for product " + productId);
        }
        if (code == 404) {
            return new CatalogProductNotFoundException("Product " + productId + " not found in catalog");
        }
        if (code == 409) {
            String message = "reserve-stock".equals(operation)
                    ? "Insufficient stock for product " + productId
                    : "Catalog stock state conflict during " + operation + " for product " + productId;
            return new CatalogStockConflictException(message);
        }
        if (code == 401 || code == 403) {
            return new CatalogUnavailableException(
                    "Catalog service rejected service authentication/authorization (HTTP " + code + ")", false, ex);
        }
        return new CatalogUnavailableException(
                "Catalog service returned server error (HTTP " + code + ")", true, ex);
    }
}