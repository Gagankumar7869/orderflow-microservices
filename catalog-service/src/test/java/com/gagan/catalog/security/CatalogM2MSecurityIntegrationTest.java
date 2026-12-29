package com.gagan.catalog.security;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.gagan.catalog.entity.Category;
import com.gagan.catalog.entity.Product;
import com.gagan.catalog.entity.StockReservation;
import com.gagan.catalog.repository.CategoryRepository;
import com.gagan.catalog.repository.ProductRepository;
import com.gagan.catalog.repository.StockReservationRepository;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class CatalogM2MSecurityIntegrationTest {

    private static final String TEST_INTERNAL_KEY = "test-only-internal-service-key";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private CategoryRepository categoryRepository;

    @Autowired
    private ProductRepository productRepository;

    @Autowired
    private StockReservationRepository stockReservationRepository;

    private Long testCategoryId;
    private Long testProductId;

    @BeforeEach
    void setUp() {
        Category category = categoryRepository.save(Category.builder()
                .name("SecCat-" + UUID.randomUUID().toString().substring(0, 8))
                .description("Security test category")
                .build());
        this.testCategoryId = category.getCategoryId();

        Product product = productRepository.save(Product.builder()
                .sku("SEC-" + UUID.randomUUID().toString().substring(0, 8))
                .name("Security Test Phone")
                .description("M2M test item")
                .price(new BigDecimal("24999.00"))
                .stockQuantity(10)
                .isActive(true)
                .category(category)
                .build());
        this.testProductId = product.getProductId();
    }

    @AfterEach
    void tearDown() {
        List<StockReservation> reservations = stockReservationRepository.findAll().stream()
                .filter(r -> r.getProductId().equals(testProductId))
                .toList();
        stockReservationRepository.deleteAll(reservations);

        if (testProductId != null) {
            productRepository.deleteById(testProductId);
        }
        if (testCategoryId != null) {
            categoryRepository.deleteById(testCategoryId);
        }
    }

    @Test
    void publicGetProduct_WithoutCredentials_ShouldReturn200() throws Exception {
        mockMvc.perform(get("/api/v1/products/{productId}", testProductId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.productId").value(testProductId))
                .andExpect(jsonPath("$.stockQuantity").value(10));
    }

    @Test
    void reserveStock_WithoutCredentials_ShouldReturn401() throws Exception {
        String body = objectMapper.writeValueAsString(Map.of(
                "orderReference", "ORD-UNAUTH-01",
                "quantity", 2
        ));

        mockMvc.perform(post("/api/v1/products/{productId}/reserve-stock", testProductId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void reserveStock_WithInvalidInternalKey_ShouldReturn401() throws Exception {
        String body = objectMapper.writeValueAsString(Map.of(
                "orderReference", "ORD-BADKEY-01",
                "quantity", 2
        ));

        mockMvc.perform(post("/api/v1/products/{productId}/reserve-stock", testProductId)
                        .header(InternalServiceAuthenticationFilter.INTERNAL_KEY_HEADER, "invalid-key")
                        .header(InternalServiceAuthenticationFilter.INTERNAL_SERVICE_NAME_HEADER, "order-service")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void cancelConfirmedStock_WithoutCredentials_ShouldReturn401() throws Exception {
        String body = objectMapper.writeValueAsString(Map.of(
                "orderReference", "ORD-CANCEL-UNAUTH-01"
        ));

        mockMvc.perform(post("/api/v1/products/{productId}/cancel-confirmed-stock", testProductId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void stockLifecycle_WithValidInternalKey_ShouldReserveConfirmAndCancelConfirmedStock() throws Exception {
        String orderRef = "ORD-M2M-" + UUID.randomUUID().toString().substring(0, 8);

        String reserveBody = objectMapper.writeValueAsString(Map.of(
                "orderReference", orderRef,
                "quantity", 3
        ));
        String refBody = objectMapper.writeValueAsString(Map.of(
                "orderReference", orderRef
        ));

        mockMvc.perform(post("/api/v1/products/{productId}/reserve-stock", testProductId)
                        .header(InternalServiceAuthenticationFilter.INTERNAL_KEY_HEADER, TEST_INTERNAL_KEY)
                        .header(InternalServiceAuthenticationFilter.INTERNAL_SERVICE_NAME_HEADER, "order-service")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(reserveBody))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.stockQuantity").value(7));

        mockMvc.perform(post("/api/v1/products/{productId}/confirm-stock", testProductId)
                        .header(InternalServiceAuthenticationFilter.INTERNAL_KEY_HEADER, TEST_INTERNAL_KEY)
                        .header(InternalServiceAuthenticationFilter.INTERNAL_SERVICE_NAME_HEADER, "order-service")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(refBody))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.stockQuantity").value(7));

        mockMvc.perform(post("/api/v1/products/{productId}/cancel-confirmed-stock", testProductId)
                        .header(InternalServiceAuthenticationFilter.INTERNAL_KEY_HEADER, TEST_INTERNAL_KEY)
                        .header(InternalServiceAuthenticationFilter.INTERNAL_SERVICE_NAME_HEADER, "order-service")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(refBody))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.stockQuantity").value(10));
    }

    @Test
    void createProduct_WithInternalServiceKeyOnly_ShouldReturn403() throws Exception {
        String body = objectMapper.writeValueAsString(Map.of(
                "sku", "FORBIDDEN-" + UUID.randomUUID().toString().substring(0, 6),
                "productName", "Internal Blocked Product",
                "description", "Requires ROLE_ADMIN",
                "price", 1999.00,
                "stockQuantity", 5,
                "categoryId", testCategoryId
        ));

        mockMvc.perform(post("/api/v1/products")
                        .header(InternalServiceAuthenticationFilter.INTERNAL_KEY_HEADER, TEST_INTERNAL_KEY)
                        .header(InternalServiceAuthenticationFilter.INTERNAL_SERVICE_NAME_HEADER, "order-service")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isForbidden());
    }
}
