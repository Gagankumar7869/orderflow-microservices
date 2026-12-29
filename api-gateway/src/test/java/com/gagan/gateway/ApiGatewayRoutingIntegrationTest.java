package com.gagan.gateway;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.reactive.AutoConfigureWebTestClient;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.reactive.server.WebTestClient;

import com.gagan.gateway.filter.CorrelationIdGlobalFilter;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureWebTestClient
class ApiGatewayRoutingIntegrationTest {

    private static HttpServer mockBackend;
    private static final AtomicReference<String> lastPath = new AtomicReference<>();
    private static final Map<String, String> lastHeaders = new ConcurrentHashMap<>();

    @Autowired
    private WebTestClient webTestClient;

    @BeforeAll
    static void startMockBackend() throws IOException {
        mockBackend = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        mockBackend.createContext("/", ApiGatewayRoutingIntegrationTest::handleRequest);
        mockBackend.start();
    }

    @AfterAll
    static void stopMockBackend() {
        if (mockBackend != null) {
            mockBackend.stop(0);
        }
    }

    @BeforeEach
    void resetCapturedRequest() {
        lastPath.set(null);
        lastHeaders.clear();
    }

    private static void handleRequest(HttpExchange exchange) throws IOException {
        lastPath.set(exchange.getRequestURI().getRawPath());
        lastHeaders.clear();
        exchange.getRequestHeaders().forEach((k, v) -> {
            if (!v.isEmpty()) {
                lastHeaders.put(k.toLowerCase(), v.get(0));
            }
        });

        byte[] body = ("{\"routedPath\":\"" + exchange.getRequestURI().getRawPath() + "\"}")
                .getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(200, body.length);
        try (OutputStream os = exchange.getResponseBody()) {
            os.write(body);
        }
    }

    @DynamicPropertySource
    static void registerBackendUrls(DynamicPropertyRegistry registry) {
        String baseUrl = "http://127.0.0.1:" + mockBackend.getAddress().getPort();
        registry.add("IDENTITY_SERVICE_URL", () -> baseUrl);
        registry.add("CATALOG_SERVICE_URL", () -> baseUrl);
        registry.add("ORDER_SERVICE_URL", () -> baseUrl);
    }

    @Test
    void identityRoute_ShouldForwardAuthAndPreserveCorrelationId() {
        webTestClient.get()
                .uri("/api/v1/users/me")
                .header("Authorization", "Bearer sample-jwt-token")
                .header(CorrelationIdGlobalFilter.CORRELATION_ID_HEADER, "corr-12345")
                .exchange()
                .expectStatus().isOk()
                .expectHeader().valueEquals(CorrelationIdGlobalFilter.CORRELATION_ID_HEADER, "corr-12345")
                .expectBody().jsonPath("$.routedPath").isEqualTo("/api/v1/users/me");

        assertEquals("/api/v1/users/me", lastPath.get());
        assertEquals("Bearer sample-jwt-token", lastHeaders.get("authorization"));
        assertEquals("corr-12345", lastHeaders.get("x-correlation-id"));
    }

    @Test
    void catalogRoute_ShouldStripUntrustedInternalAndSpoofedHeaders() {
        webTestClient.post()
                .uri("/api/v1/products/1/reserve-stock")
                .header("X-Internal-Service-Key", "stolen-or-guessed-key")
                .header("X-Internal-Service-Name", "order-service")
                .header("X-User-Id", "999")
                .header("X-User-Role", "ADMIN")
                .exchange()
                .expectStatus().isOk()
                .expectHeader().exists(CorrelationIdGlobalFilter.CORRELATION_ID_HEADER);

        assertEquals("/api/v1/products/1/reserve-stock", lastPath.get());
        assertNull(lastHeaders.get("x-internal-service-key"), "Internal key must be stripped at gateway");
        assertNull(lastHeaders.get("x-internal-service-name"), "Internal service name must be stripped at gateway");
        assertNull(lastHeaders.get("x-user-id"), "Spoofed X-User-Id must be stripped at gateway");
        assertNull(lastHeaders.get("x-user-role"), "Spoofed X-User-Role must be stripped at gateway");
        assertNotNull(lastHeaders.get("x-correlation-id"));
        assertFalse(lastHeaders.get("x-correlation-id").isBlank());
    }

    @Test
    void orderRoute_ShouldForwardIdempotencyKeyAndAuthorization() {
        webTestClient.post()
                .uri("/api/v1/orders")
                .header("Authorization", "Bearer customer-jwt")
                .header("Idempotency-Key", "idem-key-001")
                .exchange()
                .expectStatus().isOk()
                .expectBody().jsonPath("$.routedPath").isEqualTo("/api/v1/orders");

        assertEquals("/api/v1/orders", lastPath.get());
        assertEquals("Bearer customer-jwt", lastHeaders.get("authorization"));
        assertEquals("idem-key-001", lastHeaders.get("idempotency-key"));
    }

    @Test
    void actuatorHealth_ShouldReturnUp() {
        webTestClient.get()
                .uri("/actuator/health")
                .exchange()
                .expectStatus().isOk()
                .expectBody().jsonPath("$.status").isEqualTo("UP");
    }

    @Test
    void unknownRoute_ShouldReturn404() {
        webTestClient.get()
                .uri("/api/v1/unknown-endpoint")
                .exchange()
                .expectStatus().isNotFound();
    }
}
