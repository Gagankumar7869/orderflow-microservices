package com.gagan.catalog;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.ActiveProfiles;

import com.gagan.catalog.constant.ErrorCodeEnum;
import com.gagan.catalog.dto.ProductResponse;
import com.gagan.catalog.dto.ReleaseStockRequest;
import com.gagan.catalog.dto.StockUpdateRequest;
import com.gagan.catalog.entity.Category;
import com.gagan.catalog.entity.Product;
import com.gagan.catalog.entity.ReservationStatus;
import com.gagan.catalog.entity.StockReservation;
import com.gagan.catalog.exception.CatalogServiceException;
import com.gagan.catalog.repository.CategoryRepository;
import com.gagan.catalog.repository.ProductRepository;
import com.gagan.catalog.repository.StockReservationRepository;
import com.gagan.catalog.service.ProductService;

@SpringBootTest
@ActiveProfiles("test")
class CancelConfirmedStockTest {

    @Autowired
    private ProductService productService;

    @Autowired
    private ProductRepository productRepository;

    @Autowired
    private CategoryRepository categoryRepository;

    @Autowired
    private StockReservationRepository stockReservationRepository;

    private Long testCategoryId;
    private Long testProductId;

    @BeforeEach
    void setUp() {
        Category category = categoryRepository.save(Category.builder()
                .name("CancelCat-" + UUID.randomUUID().toString().substring(0, 8))
                .description("Cancel confirmed stock test category")
                .build());
        this.testCategoryId = category.getCategoryId();

        Product product = productRepository.save(Product.builder()
                .sku("CAN-" + UUID.randomUUID().toString().substring(0, 8))
                .name("Cancel Test Phone")
                .description("Cancel test item")
                .price(new BigDecimal("19999.00"))
                .stockQuantity(10)
                .isActive(true)
                .category(category)
                .build());
        this.testProductId = product.getProductId();
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();

        List<StockReservation> testReservations = stockReservationRepository.findAll().stream()
                .filter(r -> r.getProductId().equals(testProductId))
                .toList();
        stockReservationRepository.deleteAll(testReservations);

        if (testProductId != null) {
            productRepository.deleteById(testProductId);
        }
        if (testCategoryId != null) {
            categoryRepository.deleteById(testCategoryId);
        }
    }

    private void authenticateInternalService(String serviceName) {
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(
                        serviceName, null, List.of(new SimpleGrantedAuthority("ROLE_INTERNAL_SERVICE"))
                )
        );
    }

    @Test
    void cancelConfirmedStock_ShouldTransitionConfirmedToReleasedAndRestoreStock() {
        String orderRef = "ORD-CAN-OK-" + UUID.randomUUID().toString().substring(0, 8);
        authenticateInternalService("order-service");

        productService.reserveStock(testProductId, StockUpdateRequest.builder()
                .orderReference(orderRef)
                .quantity(4)
                .build());
        productService.confirmStock(testProductId, ReleaseStockRequest.builder()
                .orderReference(orderRef)
                .build());

        ProductResponse response = productService.cancelConfirmedStock(testProductId, ReleaseStockRequest.builder()
                .orderReference(orderRef)
                .build());

        assertEquals(10, response.getStockQuantity());
        StockReservation updated = stockReservationRepository
                .findByOrderReferenceAndProductId(orderRef, testProductId)
                .orElseThrow();
        assertEquals(ReservationStatus.RELEASED, updated.getStatus());
    }

    @Test
    void cancelConfirmedStock_WhenCalledTwice_ShouldBeIdempotentAndNotDoubleRestoreStock() {
        String orderRef = "ORD-CAN-IDEM-" + UUID.randomUUID().toString().substring(0, 8);
        authenticateInternalService("order-service");

        productService.reserveStock(testProductId, StockUpdateRequest.builder()
                .orderReference(orderRef)
                .quantity(4)
                .build());
        productService.confirmStock(testProductId, ReleaseStockRequest.builder()
                .orderReference(orderRef)
                .build());

        ProductResponse first = productService.cancelConfirmedStock(testProductId, ReleaseStockRequest.builder()
                .orderReference(orderRef)
                .build());
        ProductResponse second = productService.cancelConfirmedStock(testProductId, ReleaseStockRequest.builder()
                .orderReference(orderRef)
                .build());

        assertEquals(10, first.getStockQuantity());
        assertEquals(10, second.getStockQuantity());
    }

    @Test
    void cancelConfirmedStock_WhenReservationStillReserved_ShouldTransitionToReleasedAndRestoreStock() {
        String orderRef = "ORD-CAN-RES-" + UUID.randomUUID().toString().substring(0, 8);
        authenticateInternalService("order-service");

        productService.reserveStock(testProductId, StockUpdateRequest.builder()
                .orderReference(orderRef)
                .quantity(3)
                .build());

        ProductResponse response = productService.cancelConfirmedStock(testProductId, ReleaseStockRequest.builder()
                .orderReference(orderRef)
                .build());

        assertEquals(10, response.getStockQuantity());
        StockReservation updated = stockReservationRepository
                .findByOrderReferenceAndProductId(orderRef, testProductId)
                .orElseThrow();
        assertEquals(ReservationStatus.RELEASED, updated.getStatus());
    }

    @Test
    void cancelConfirmedStock_WhenReservationNotFound_ShouldThrowReservationNotFound() {
        authenticateInternalService("order-service");

        CatalogServiceException ex = assertThrows(CatalogServiceException.class, () ->
                productService.cancelConfirmedStock(testProductId, ReleaseStockRequest.builder()
                        .orderReference("ORD-MISSING-999")
                        .build())
        );

        assertEquals(ErrorCodeEnum.RESERVATION_NOT_FOUND.getErrorCode(), ex.getErrorCode());
    }

    @Test
    void cancelConfirmedStock_WhenCalledByDifferentOwner_ShouldThrowAccessDenied() {
        String orderRef = "ORD-CAN-OWN-" + UUID.randomUUID().toString().substring(0, 8);
        authenticateInternalService("order-service");

        productService.reserveStock(testProductId, StockUpdateRequest.builder()
                .orderReference(orderRef)
                .quantity(4)
                .build());
        productService.confirmStock(testProductId, ReleaseStockRequest.builder()
                .orderReference(orderRef)
                .build());

        authenticateInternalService("other-service");

        CatalogServiceException ex = assertThrows(CatalogServiceException.class, () ->
                productService.cancelConfirmedStock(testProductId, ReleaseStockRequest.builder()
                        .orderReference(orderRef)
                        .build())
        );

        assertEquals(ErrorCodeEnum.ACCESS_DENIED.getErrorCode(), ex.getErrorCode());
        assertEquals(6, productRepository.findById(testProductId).orElseThrow().getStockQuantity());
    }

    @Test
    void concurrentCancelConfirmedStock_ShouldRestoreStockOnlyOnce() throws InterruptedException {
        String orderRef = "ORD-CAN-CONC-" + UUID.randomUUID().toString().substring(0, 8);
        authenticateInternalService("order-service");

        productService.reserveStock(testProductId, StockUpdateRequest.builder()
                .orderReference(orderRef)
                .quantity(4)
                .build());
        productService.confirmStock(testProductId, ReleaseStockRequest.builder()
                .orderReference(orderRef)
                .build());

        int threads = 5;
        ExecutorService executor = Executors.newFixedThreadPool(threads);
        CountDownLatch readyLatch = new CountDownLatch(threads);
        CountDownLatch startLatch = new CountDownLatch(1);
        CountDownLatch doneLatch = new CountDownLatch(threads);

        AtomicInteger successCount = new AtomicInteger(0);
        AtomicInteger conflictCount = new AtomicInteger(0);
        AtomicInteger unexpectedErrorCount = new AtomicInteger(0);

        for (int i = 0; i < threads; i++) {
            executor.submit(() -> {
                try {
                    authenticateInternalService("order-service");
                    readyLatch.countDown();
                    startLatch.await();

                    productService.cancelConfirmedStock(testProductId, ReleaseStockRequest.builder()
                            .orderReference(orderRef)
                            .build());
                    successCount.incrementAndGet();
                } catch (CatalogServiceException ex) {
                    if (ErrorCodeEnum.RESERVATION_ALREADY_RELEASED.getErrorCode().equals(ex.getErrorCode())) {
                        conflictCount.incrementAndGet();
                    } else {
                        unexpectedErrorCount.incrementAndGet();
                    }
                } catch (Exception ex) {
                    unexpectedErrorCount.incrementAndGet();
                } finally {
                    SecurityContextHolder.clearContext();
                    doneLatch.countDown();
                }
            });
        }

        readyLatch.await();
        startLatch.countDown();
        doneLatch.await();
        executor.shutdown();

        Product updatedProduct = productRepository.findById(testProductId).orElseThrow();
        StockReservation updatedReservation = stockReservationRepository
                .findByOrderReferenceAndProductId(orderRef, testProductId)
                .orElseThrow();

        assertEquals(0, unexpectedErrorCount.get(), "No unexpected exceptions should occur");
        assertEquals(10, updatedProduct.getStockQuantity(), "Stock must be restored from 6 to 10 exactly once");
        assertEquals(ReservationStatus.RELEASED, updatedReservation.getStatus());
        assertEquals(threads, successCount.get(),
                "Expected all concurrent cancels to resolve idempotently (conflicts=" + conflictCount.get() + ")");
    }
}
