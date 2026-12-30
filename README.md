# OrderFlow – Distributed Order & Inventory Management Platform

[![OrderFlow CI](https://github.com/Gagankumar7869/orderflow-microservices/actions/workflows/ci.yml/badge.svg)](https://github.com/Gagankumar7869/orderflow-microservices/actions/workflows/ci.yml)

A production-oriented order and inventory management microservices backend engineered with **Java 17**, **Spring Boot 3**, **Spring Cloud Gateway**, **Spring Security (JWT + M2M API Key)**, **Spring Data JPA**, **Flyway**, **MySQL 8**, **Docker**, and **GitHub Actions**.

OrderFlow solves high-concurrency inventory reservation, idempotent checkout orchestration, defense-in-depth service security, and compensating rollbacks across isolated service databases without distributed two-phase commit (2PC) locks.

---

## System Architecture

All external traffic enters through `api-gateway` (`8080`). Downstream domain services own isolated MySQL schemas with zero cross-service foreign keys and enforce fail-closed secret configuration.

```mermaid
flowchart TB
    Client["Client (Web / Mobile / Postman)"]

    subgraph Edge["Edge Layer"]
        GW["api-gateway (:8080)<br/>Spring Cloud Gateway (Netty/WebFlux)<br/>• Path Routing<br/>• X-Correlation-Id Tracing<br/>• Strips Untrusted Internal/User Headers"]
    end

    subgraph Services["Microservices Layer"]
        ID["identity-service (:8081)<br/>Auth, BCrypt, Roles<br/>Stateless JWT Issuance"]
        CAT["catalog-service (:8082)<br/>Products, Categories<br/>Atomic Stock Reservation & State Machine"]
        ORD["order-service (:8083)<br/>Idempotent Checkout Saga<br/>Compensating Rollback & Cancellation"]
    end

    subgraph Databases["Isolated MySQL 8 Schemas (Flyway Managed)"]
        DB_ID[("orderflow_identity_db<br/>• users")]
        DB_CAT[("orderflow_catalog_db<br/>• categories<br/>• products<br/>• stock_reservations")]
        DB_ORD[("orderflow_order_db<br/>• orders<br/>• order_items<br/>• idempotency_records")]
    end

    Client -->|"HTTPS / REST + Bearer JWT"| GW

    GW -->|"/api/v1/auth/**<br/>/api/v1/users/**"| ID
    GW -->|"/api/v1/categories/**<br/>/api/v1/products/**"| CAT
    GW -->|"/api/v1/orders/**"| ORD

    ORD -->|"Internal M2M REST<br/>X-Internal-Service-Key"| CAT

    ID --> DB_ID
    CAT --> DB_CAT
    ORD --> DB_ORD
```

---

## End-to-End Request & Checkout Saga Flow

Because a local database transaction in `order-service` cannot roll back committed HTTP mutations in `catalog-service`, checkout runs as a synchronous **two-phase Saga** with idempotent retries and compensating stock release.

```mermaid
sequenceDiagram
    autonumber
    actor Customer
    participant GW as api-gateway (:8080)
    participant ID as identity-service (:8081)
    participant ORD as order-service (:8083)
    participant CAT as catalog-service (:8082)

    %% Authentication
    Customer->>GW: POST /api/v1/auth/login
    GW->>ID: Forward (adds X-Correlation-Id)
    ID-->>Customer: 200 OK (Signed HMAC-SHA256 JWT)

    %% Checkout Saga
    Customer->>GW: POST /api/v1/orders<br/>(Bearer JWT + Idempotency-Key)
    GW->>GW: Strip X-Internal-Service-Key & X-User-* headers
    GW->>ORD: Forward request + X-Correlation-Id
    ORD->>ORD: Verify JWT & check Idempotency-Key

    ORD->>CAT: POST /api/v1/products/{id}/reserve-stock<br/>(X-Internal-Service-Key + orderReference)
    CAT->>CAT: Atomic conditional stock decrement<br/>Insert stock_reservations (RESERVED)
    CAT-->>ORD: 200 OK (Reserved + authoritative price)

    ORD->>ORD: Persist Order & OrderItems in orderflow_order_db

    alt Local Persistence Succeeds
        ORD->>CAT: POST /api/v1/products/{id}/confirm-stock<br/>(X-Internal-Service-Key)
        CAT->>CAT: Atomic transition: RESERVED -> CONFIRMED
        CAT-->>ORD: 200 OK
        ORD-->>Customer: 201 Created (CONFIRMED + X-Correlation-Id)
    else Local Persistence or Downstream Step Fails
        ORD->>CAT: POST /api/v1/products/{id}/release-stock<br/>(Compensating Rollback)
        CAT->>CAT: Atomic transition: RESERVED -> RELEASED<br/>Restore stock quantity
        CAT-->>ORD: 200 OK
        ORD-->>Customer: 4xx/5xx Error (Zero leaked inventory)
    end

    %% Authenticated Cancellation
    Customer->>GW: POST /api/v1/orders/{orderId}/cancel (Bearer JWT)
    GW->>ORD: Forward request
    ORD->>ORD: Verify order ownership
    ORD->>CAT: POST /api/v1/products/{id}/cancel-confirmed-stock<br/>(X-Internal-Service-Key)
    CAT->>CAT: Atomic transition: CONFIRMED -> RELEASED<br/>Restore stock idempotently (READ_COMMITTED)
    CAT-->>ORD: 200 OK
    ORD-->>Customer: 200 OK (Order CANCELLED)
```

---

## Microservices Topology & Database Ownership

| Service | Port | Database Schema | Owned Tables | Core Responsibility |
| :--- | :---: | :--- | :--- | :--- |
| **api-gateway** | `8080` | None | None | Single external entry point, path routing, `X-Correlation-Id` tracing, latency logging, and edge header sanitization. |
| **identity-service** | `8081` | `orderflow_identity_db` | `users` | User registration, BCrypt password hashing, role management (`CUSTOMER`, `ADMIN`), and stateless JWT issuance. |
| **catalog-service** | `8082` | `orderflow_catalog_db` | `categories`, `products`, `stock_reservations` | Catalog APIs, atomic stock reservation/confirmation/cancellation, M2M key authentication, and concurrency control. |
| **order-service** | `8083` | `orderflow_order_db` | `orders`, `order_items`, `idempotency_records` | Payload-validated idempotent checkout, two-phase inventory orchestration, compensating rollback, and order cancellation. |

**Database Isolation Rule:** Cross-service SQL foreign keys are strictly prohibited. Every service manages its own schema via Flyway migrations (`spring.jpa.hibernate.ddl-auto=validate`) and exchanges domain references strictly through JWT claims or REST contracts.

---

## Security Architecture (Defense-in-Depth)

1. **Edge Header Sanitization (`api-gateway`):** Strips `X-Internal-Service-Key`, `X-Internal-Service-Name`, `X-User-Id`, `X-User-Email`, and `X-User-Role` from every external request before proxying downstream. Even if an external caller supplies the real internal key to `:8080`, the gateway drops it and `catalog-service` rejects the call with `401 Unauthorized`.
2. **Stateless JWT Verification:** `identity-service` signs HMAC-SHA256 tokens; `catalog-service` and `order-service` independently validate tokens using the shared `JWT_SECRET`.
3. **Internal Machine-to-Machine (M2M) Authentication:** Stock mutation endpoints on `catalog-service` require `hasAnyRole('INTERNAL_SERVICE', 'ADMIN')`. `InternalServiceAuthenticationFilter` validates `X-Internal-Service-Key` using constant-time byte comparison (`MessageDigest.isEqual`) and grants `ROLE_INTERNAL_SERVICE` (explicitly blocked with `403 Forbidden` from `ROLE_ADMIN`-only catalog creation endpoints).
4. **Fail-Closed Configuration:** Base `application.properties` files and `docker-compose.yml` contain zero hardcoded database passwords, JWT secrets, or internal service keys. Services refuse to boot unless required environment variables are explicitly supplied.
5. **Container & Network Isolation:** All four services build via multi-stage Dockerfiles into minimal non-root Eclipse Temurin 17 JRE runtime images. In Docker Compose, only `api-gateway` (`:8080`) binds to a host port; MySQL 8 and downstream services (`8081`–`8083`) communicate strictly over the private `orderflow-net` bridge network.

---

## Concurrency & Data Consistency Guarantees

### 1. Atomic Stock Reservation & 3-State Machine
To prevent overselling under competing checkouts without table-level locks, `catalog-service` pairs atomic conditional SQL stock updates with a `stock_reservations` table constrained by a unique key (`uk_reservation_order_product` on `(order_reference, product_id)`).

Each reservation progresses through a strict 3-state lifecycle (`ReservationStatus`):
- **`RESERVED`:** Stock is atomically deducted on checkout initiation. Concurrent duplicate retries for the same `(order_reference, product_id)` resolve idempotently via the unique constraint.
- **`CONFIRMED`:** Finalized after `order-service` persists the order. Confirmed reservations cannot be rolled back via `release-stock`.
- **`RELEASED`:** Stock is atomically restored during checkout compensation (`release-stock`) or authenticated order cancellation (`cancel-confirmed-stock`).

### 2. Eliminating Stale Reads Under Concurrent State Transitions
State transitions (`releaseStock`, `confirmStock`, `cancelConfirmedStock`) execute conditional atomic updates (`updateStatusAtomically`). Under MySQL's default `REPEATABLE READ` isolation combined with Hibernate's L1 persistence cache, threads losing a concurrent race could re-read a stale cached row instead of seeing the committed transition.

All state-transition methods run under `@Transactional(isolation = Isolation.READ_COMMITTED)` and invoke `entityManager.clear()` before re-reading on `transitioned == 0`, guaranteeing idempotent resolution under 5-thread concurrent cancellations while restoring stock at most once.

---

## API Surface (via API Gateway `:8080`)

| Route Pattern | Target Service | Auth Requirement | Purpose |
| :--- | :--- | :--- | :--- |
| `POST /api/v1/auth/register`, `/login` | `identity-service` | Public | Register customer accounts and obtain JWTs |
| `GET /api/v1/users/**` | `identity-service` | Bearer JWT | Authenticated user profile operations |
| `GET /api/v1/categories/**`, `/api/v1/products/**` | `catalog-service` | Public | Browse active categories and products |
| `POST /api/v1/categories`, `/api/v1/products` | `catalog-service` | `ROLE_ADMIN` JWT | Create categories and products |
| `POST /api/v1/products/{id}/*-stock` | `catalog-service` | Internal M2M only | Reserve, confirm, release, or cancel stock (blocked at gateway edge) |
| `POST /api/v1/orders`, `GET /api/v1/orders/**` | `order-service` | Bearer JWT | Idempotent checkout and order history |
| `POST /api/v1/orders/{orderId}/cancel` | `order-service` | Bearer JWT (Owner) | Cancel order and restore confirmed inventory |
| `GET /actuator/health` | `api-gateway` | Public | Gateway liveness check |

---

## Automated Test Coverage & CI

- **`catalog-service` (22 tests):**
  - `InternalServiceAuthenticationFilterTest` — Unit tests for valid key + caller principal, missing key passthrough, invalid key context clearing, and fail-closed blank key handling.
  - `CatalogM2MSecurityIntegrationTest` — Full `MockMvc` security filter-chain tests covering public reads (`200`), unauthenticated/invalid-key rejection (`401`), valid M2M reserve → confirm → cancel lifecycle (`200`), and `ROLE_INTERNAL_SERVICE` blocked from admin product creation (`403`).
  - `StockReservationConcurrencyTest` — Multi-threaded oversell prevention, duplicate reservation idempotency, concurrent release protection, and confirmed-reservation guards.
  - `CancelConfirmedStockTest` — Happy-path cancellation, repeat-cancel idempotency, cross-owner `ACCESS_DENIED`, and 5-thread concurrent cancellation restoring stock exactly once.
- **`api-gateway` (5 tests):**
  - `ApiGatewayRoutingIntegrationTest` — `WebTestClient` integration tests verifying route forwarding, `Authorization` + `Idempotency-Key` passthrough, `X-Correlation-Id` generation/preservation, untrusted header stripping, `/actuator/health`, and `404` on unknown routes.
- **`identity-service` & `order-service`:** Spring context, Flyway validation, and service-level compilation/verification suites.
- **GitHub Actions CI (`.github/workflows/ci.yml`):** Every push and PR to `main` executes two sequential jobs:
  1. **Maven Build & Integration Tests** — Boots MySQL 8.0, runs all 22 `catalog-service` tests and 5 `api-gateway` integration tests, and compiles `identity-service` and `order-service`.
  2. **Docker Compose Edge & Isolation Smoke Test** — Builds all four multi-stage Docker images, waits for all five healthchecks to pass, and asserts gateway health (`UP`), `X-Correlation-Id` injection, spoofed `X-Internal-Service-Key` rejection (`401` / `errorCode: 20017`), downstream routing, and host port isolation (`8081`–`8083`).

---

## Quick Start & Running Tests Locally

### Required Runtime Environment Variables

| Variable | Used By | Purpose |
| :--- | :--- | :--- |
| `DB_PASSWORD` | `mysql`, `identity`, `catalog`, `order` | MySQL 8 password (required, fail-closed) |
| `JWT_SECRET` | `identity`, `catalog`, `order` | Shared Base64-encoded 256-bit HMAC-SHA256 signing key (`openssl rand -base64 32`) |
| `INTERNAL_SERVICE_KEY` | `catalog`, `order` | Shared M2M secret for internal stock mutation endpoints |
| `APP_ADMIN_PASSWORD` | `identity` | Bootstrap admin password (required, fail-closed) |

### Run with Docker Compose (Recommended)

Only `api-gateway` (`:8080`) is exposed to the host; MySQL 8 and all downstream microservices remain isolated on the internal `orderflow-net` Docker bridge network.

```bash
cp .env.example .env
# Populate DB_PASSWORD, JWT_SECRET, INTERNAL_SERVICE_KEY, and APP_ADMIN_PASSWORD in .env

docker compose up --build -d
```

Verify edge health and routing:

```bash
curl http://localhost:8080/actuator/health
curl -s -D - -o /dev/null http://localhost:8080/api/v1/products | grep -E "HTTP/|X-Correlation-Id"
```

Stop and remove containers when finished:

```bash
docker compose down
```

### Run Test Suites (via Maven Wrapper)

Ensure MySQL 8 is running locally on port `3306`, then run:

```bash
# Gateway tests (no database required)
(cd api-gateway && ./mvnw test)

# Domain service tests
(cd identity-service && DB_PASSWORD='your_mysql_password' ./mvnw test)
(cd catalog-service  && DB_PASSWORD='your_mysql_password' ./mvnw test)
(cd order-service    && DB_PASSWORD='your_mysql_password' ./mvnw test)
```

---

## Roadmap

- [x] **Containerization & CI:** Multi-stage `Dockerfile`s for all 4 services, fail-closed `docker-compose.yml` exposing only `api-gateway` (`8080`), and a GitHub Actions CI pipeline running all Maven test suites + a live containerized smoke test.
- [ ] **Event-Driven Notifications:** Transactional Outbox (`outbox_events`) in `order-service` publishing `ORDER_CONFIRMED` and `ORDER_CANCELLED` events to Apache Kafka (KRaft) with an idempotent `notification-service` consumer and Dead Letter Topic (DLT).