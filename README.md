<p align="center">
  <img src="docs/assets/banner.svg" width="100%" alt="Garbigo Wallet Service: one USD wallet and five payment providers"/>
</p>

<div align="center">

[![Java 21](https://img.shields.io/badge/Java-21-ED8B00?style=for-the-badge&logo=openjdk&logoColor=white)](https://openjdk.org/projects/jdk/21/)
[![Spring Boot 4.x](https://img.shields.io/badge/Spring_Boot-4.x-6DB33F?style=for-the-badge&logo=springboot&logoColor=white)](https://spring.io/projects/spring-boot)
[![MongoDB Spring Data](https://img.shields.io/badge/MongoDB-Spring_Data-47A248?style=for-the-badge&logo=mongodb&logoColor=white)](https://www.mongodb.com)
[![Redis Bucket4j](https://img.shields.io/badge/Redis-Bucket4j-DC382D?style=for-the-badge&logo=redis&logoColor=white)](https://redis.io)
[![Maven build](https://img.shields.io/badge/Maven-build-C71A36?style=for-the-badge&logo=apachemaven&logoColor=white)](https://maven.apache.org)

![M-PESA Daraja](https://img.shields.io/badge/M--PESA-Daraja-00A651?style=flat-square)
![Stripe Connect](https://img.shields.io/badge/Stripe-Connect-635BFF?style=flat-square&logo=stripe&logoColor=white)
![PayPal Payouts](https://img.shields.io/badge/PayPal-Payouts-00457C?style=flat-square&logo=paypal&logoColor=white)
![Flutterwave v4](https://img.shields.io/badge/Flutterwave-v4-F5A623?style=flat-square)
![NOWPayments crypto](https://img.shields.io/badge/NOWPayments-crypto-00D4AA?style=flat-square)
[![Postman collection](https://img.shields.io/badge/Postman-collection-FF6C37?style=flat-square&logo=postman&logoColor=white)](#console-and-postman)
![Port 8084](https://img.shields.io/badge/Port-8084-D9962B?style=flat-square)
[![Last commit](https://img.shields.io/github/last-commit/peacemakerbill/garbigo-wallet-service?style=flat-square&color=0C7A5B)](https://github.com/peacemakerbill/garbigo-wallet-service/commits/main)
[![Issues](https://img.shields.io/github/issues/peacemakerbill/garbigo-wallet-service?style=flat-square&color=0C7A5B)](https://github.com/peacemakerbill/garbigo-wallet-service/issues)
[![Stars](https://img.shields.io/github/stars/peacemakerbill/garbigo-wallet-service?style=flat-square&color=0C7A5B)](https://github.com/peacemakerbill/garbigo-wallet-service/stargazers)

**[Quick start](#quick-start)** &nbsp;|&nbsp; **[Platform](#at-a-glance)** &nbsp;|&nbsp; **[Architecture](#architecture)** &nbsp;|&nbsp; **[Deposits](#how-deposits-work-all-providers)** &nbsp;|&nbsp; **[Disbursements](#how-disbursements-work-all-providers)** &nbsp;|&nbsp; **[API](#api-reference)** &nbsp;|&nbsp; **[Configuration](#configuration-reference)** &nbsp;|&nbsp; **[Troubleshooting](#troubleshooting)**

</div>

<img src="docs/assets/divider.svg" width="100%" alt=""/>

**Garbigo Wallet Service** is the money layer of the Garbigo smart waste platform. Every user has one wallet held in US dollars, whichever of five payment rails moved the money in or out. Clients top up with M-Pesa, cards, PayPal, Flutterwave or crypto, collectors are paid from the client's wallet when a job is done, and administrators see what moved, what the platform earned and what still needs follow up. It is a Spring Boot service on port **8084**.

> **Disclaimer.** This is an independent project and is not affiliated with or endorsed by Safaricom, Stripe, PayPal, Flutterwave or NOWPayments. M-PESA is a trademark of Safaricom PLC. Always follow each provider's current documentation for onboarding and go live.

<img src="docs/assets/platform.svg" width="100%" alt="The Garbigo platform: the Flutter app talks to the auth, collection, messenger, wallet and C2B services. This service is highlighted."/>

<a id="at-a-glance"></a>

## <img src="docs/assets/icons/target.svg" width="30" height="30" align="top" alt=""/> At a glance

| | |
|---|---|
| **Service** | `garbigo-wallet-service` |
| **Port** | `8084`. Console at `/console/`, Swagger UI through springdoc |
| **Stack** | Java 21, Spring Boot 4.2, Spring Data MongoDB, Redis, Bucket4j rate limiting, springdoc OpenAPI, Thymeleaf emails |
| **Data** | MongoDB for wallets, transactions and the ledger. Redis for cached exchange rates |
| **Currency** | Balances are USD. Provider amounts are converted at the moment money moves, with a cached live rate |
| **Identity** | Garbigo JWT for users, `X-Internal-Api-Key` for other services |
| **Used by** | `garbigo-collection-service` pays collectors, `garbigo-c2b-hakiksha-service_m-pesa` syncs accounts, `garbigo_flutter_frontend` shows the wallet |
| **Needs** | Auth service, MongoDB, Redis, and sandbox credentials for the providers you test |


<img src="docs/assets/divider.svg" width="100%" alt=""/>

<a id="quick-start"></a>

## <img src="docs/assets/icons/rocket.svg" width="30" height="30" align="top" alt=""/> Quick start

<img src="docs/assets/quickstart.svg" width="100%" alt="Three steps: clone, configure, run"/>

### Values that must match the rest of the platform

| `.env` variable | Must equal | Why |
|---|---|---|
| `JWT_SECRET` | `JWT_SECRET` in `garbigo_auth-service` | Users call the wallet with the token the auth service signed |
| `INTERNAL_API_KEY` | the same name in auth, collection and C2B | The collection service pays collectors through `POST /internal/transfer`, and C2B Hakikisha reads accounts from `GET /internal/accounts`. Both send this key |
| `AUTH_SERVICE_URL` | the auth service address, `http://localhost:8080` | Names and emails of wallet owners come from there |

Generate each secret once with `openssl rand -base64 32` and paste it everywhere.

### Prerequisites

- **Java 21**
- **Maven 3.9+**
- **MongoDB** running locally, in Docker, or on Atlas
- **Redis** running locally or hosted
- Sandbox/developer credentials for whichever payment providers you intend to test (M-Pesa Daraja, Stripe, PayPal, Flutterwave, NOWPayments)

```bash
# 1. Clone
git clone https://github.com/peacemakerbill/garbigo-wallet-service.git
cd garbigo-wallet-service

# 2. Start MongoDB and Redis (skip if you already have them)
docker run -d --name wallet-mongo -p 27017:27017 mongo:8
docker run -d --name wallet-redis -p 6379:6379 redis:7

# 3. Create your .env (see the next section), then run
mvn spring-boot:run
```

Create a `.env` file next to `pom.xml`:

```properties
# Core
MONGODB_URI=mongodb://localhost:27017/garbigo-wallet
REDIS_HOST=localhost
REDIS_PORT=6379
JWT_SECRET=<a long, random secret shared with auth-service>
INTERNAL_API_KEY=<a shared secret, identical across every Garbigo microservice>

# Auth Service Integration
AUTH_SERVICE_URL=http://localhost:8080

# M-Pesa Daraja
MPESA_CONSUMER_KEY=...
MPESA_CONSUMER_SECRET=...
MPESA_SHORTCODE=...
MPESA_PASSKEY=...
MPESA_CALLBACK_URL=...

# Stripe / PayPal / Flutterwave / NOWPayments
STRIPE_SECRET_KEY=...
PAYPAL_CLIENT_ID=...
FLUTTERWAVE_CLIENT_ID=...
NOWPAYMENTS_API_KEY=...
```

> **Important:** write `.env` values without quotes and without trailing spaces. Provider callback URLs (`MPESA_CALLBACK_URL` and similar) must be real, publicly reachable HTTPS URLs even in sandbox testing  -  a tunnel such as ngrok or Cloudflare Tunnel works for local development.

When the service is healthy you will see lines like:

```
Tomcat started on port 8084 (http) with context path '/'
M-Pesa access token generated successfully: expiresInSeconds=3599
Exchange rate refresh complete: 166 refreshed, 0 failed
```

### Build and run

```bash
# Compile and package an executable jar
mvn clean package

# Run it (environment variables or a .env in the working directory)
java -jar target/garbigo-wallet-service-0.0.1-SNAPSHOT.jar
```

**Notes**

- `.env` is loaded from the working directory. Real environment variables (Docker, Kubernetes, systemd) also work and take precedence over `.env`.
- The service starts on **port 8084** by default (`server.port` in `application.yml`).

<img src="docs/assets/divider.svg" width="100%" alt=""/>

<a id="what-is-this"></a>

## <img src="docs/assets/icons/info.svg" width="30" height="30" align="top" alt=""/> What is this?

**Garbigo Wallet Service** is the financial backbone of the Garbigo platform: a Java Spring Boot microservice that gives every user one wallet, held in one currency (USD), regardless of which of five independent payment rails actually moved the money.

Each payment gateway has its own currency conventions, its own callback shape, its own idea of what "success" means, and its own asynchronous timing. Rather than letting that complexity leak into every other Garbigo microservice, this project absorbs it entirely. It:

- exposes one consistent wallet API for deposits, disbursements, transfers, and payments, regardless of which provider is behind a given request,
- converts every provider's native settlement currency to USD at the moment money enters or leaves the wallet, using a live, cached exchange rate,
- reconciles every provider's asynchronous webhook or callback against the original transaction by an idempotency reference, so a retried delivery can never double-credit or double-debit a wallet,
- gives platform admins one place to see how much money moved, how much the platform earned, and which operations still need manual follow-up.

It was built for the Garbigo platform's own microservice ecosystem (alongside `auth-service` and the other Garbigo services), but the provider-integration boundary is isolated per service class, so adding a sixth payment rail does not require touching the wallet-crediting logic itself.

<img src="docs/assets/divider.svg" width="100%" alt=""/>

<a id="features"></a>

## <img src="docs/assets/icons/bolt.svg" width="30" height="30" align="top" alt=""/> Features

| | |
|---|---|
| **Unified USD wallet** | Every balance is held in USD as ground truth, regardless of which currency a provider actually settles in. |
| **Five payment providers, one API** | M-Pesa (STK Push, C2B, B2C, B2B, B2Pochi, Reversal, Account Balance, Transaction Status, Pull Transactions), Stripe (PaymentIntents, saved cards, Stripe Connect), PayPal (Orders, vaulting, Payouts), Flutterwave v4, NOWPayments crypto. |
| **Live currency conversion** | Scheduled background refresh from the Frankfurter API, cached in Redis and MongoDB, covering 160+ currency pairs. |
| **Wallet-to-wallet transfers** | Instant internal transfers between Garbigo users, fully commission-tracked. |
| **Direct payment processing** | Subscription- and booking-fee-style payments where the full amount is recorded as company revenue, not a percentage cut. |
| **Webhook-driven reconciliation** | Signature-verified callback handling for every provider, with idempotent processing and raw-payload audit logging. |
| **Admin financial reporting** | Daily reports, all-time system summary, balance overview, and gateway reconciliation, all normalized to USD. |
| **Automated email notifications** | Deposit, disbursement, transfer, and payment confirmations with resolved sender and recipient names. |
| **Dual authentication model** | JWT for end users, a shared internal API key for service-to-service calls from the rest of the Garbigo ecosystem. |
| **Rate limiting** | Token-bucket request throttling via Bucket4j. |
| **OpenAPI 3 documentation** | Full API spec generation via springdoc-openapi. |

<img src="docs/assets/divider.svg" width="100%" alt=""/>

<a id="supported-payment-providers"></a>

## <img src="docs/assets/icons/card.svg" width="30" height="30" align="top" alt=""/> Supported payment providers

| Provider | Deposits | Disbursements | Notes |
|---|:---:|:---:|---|
| **M-Pesa (Safaricom Daraja)** | Yes | Yes | STK Push, C2B, B2C, B2B, B2Pochi, Reversal, Account Balance, Transaction Status, Pull Transactions |
| **Stripe** | Yes | Yes | PaymentIntents, saved cards, Stripe Connect for cross-border payouts |
| **PayPal** | Yes | Yes | Orders API, vaulted payment methods, Payouts API |
| **Flutterwave (v4)** | Yes | Yes | Charges and Transfers |
| **NOWPayments** | Yes | Yes | Cryptocurrency deposits and payouts |

<img src="docs/assets/divider.svg" width="100%" alt=""/>

<a id="architecture"></a>

## <img src="docs/assets/icons/layers.svg" width="30" height="30" align="top" alt=""/> Architecture

```
┌──────────────┐      JWT       ┌────────────────────────┐
│   End User   │ ───────────── │                        │
└──────────────┘                │                        │      ┌─────────────┐
                                 │   Garbigo Wallet     │ ─── │  M-Pesa     │
┌──────────────┐  X-Internal-Api-Key     │      Service            │ ─── │  Stripe     │
│ auth-service │ ──────────── │  (this repository)     │ ─── │  PayPal     │
├──────────────┤                │                        │ ─── │ Flutterwave │
│property-serv.│ ──────────── │  MongoDB <-> Redis     │ ─── │ NOWPayments │
├──────────────┤                │                        │      └─────────────┘
│c2b-hakikisha │ ─── reads ─── │  /internal/accounts    │
└──────────────┘                └────────────────────────┘
```

**Design choices**

- **One wallet-crediting/debiting path, five thin provider integrations.** Every provider's own service class is responsible only for translating that provider's own initiation call and webhook payload into the same shared, currency-converted deposit/disbursement pipeline.
- **The webhook is the source of truth, never the initiation response.** A provider's initiation call only ever returns a pending reference  -  the wallet is only credited or the disbursement only finalized once a signed webhook confirms the outcome.
- **Sibling services never call payment providers directly.** `auth-service` and the other Garbigo services reach payment functionality only through this service's `/internal/**` API, keyed by a shared internal API key.

<img src="docs/assets/divider.svg" width="100%" alt=""/>

<a id="how-deposits-work-all-providers"></a>

## <img src="docs/assets/icons/arrow-down.svg" width="30" height="30" align="top" alt=""/> How deposits work (all providers)

```mermaid
sequenceDiagram
    autonumber
    participant U as User
    participant WS as Wallet Service
    participant P as Payment Provider
    participant DB as MongoDB

    U->>WS: POST deposit request (provider-specific endpoint)
    WS->>P: Initiate payment
    P-->>WS: Pending reference (checkout ID, order ID, payment ID, etc.)
    WS-->>U: Reference / next action (STK prompt, redirect URL, QR code, etc.)

    Note over U,P: User completes payment on the provider's own side

    P->>WS: Signed webhook / callback
    WS->>WS: Verify signature (HMAC, ResultURL allowlist, or Verify Webhook Signature API)
    WS->>DB: Match by reference, credit wallet (converted to USD)
    WS->>U: Email confirmation
```

This single shape covers M-Pesa STK Push, Stripe PaymentIntents, PayPal Orders, Flutterwave Charges, and NOWPayments crypto deposits. Only the provider-specific initiation call and callback payload shape differ; the reconciliation pattern itself does not.

| Provider | Initiation | Webhook signal | Signature verification |
|---|---|---|---|
| M-Pesa | STK Push (`/mpesa/stkpush`) or Pull Transactions | Safaricom ResultURL callback | IP allowlist at gateway/firewall level |
| Stripe | PaymentIntent creation | `payment_intent.succeeded` webhook event | Stripe webhook signing secret |
| PayPal | Order creation | `CHECKOUT.ORDER.APPROVED` / `PAYMENT.CAPTURE.COMPLETED` webhook | PayPal Verify Webhook Signature API |
| Flutterwave | Charge creation | `charge.completed` webhook | HMAC-SHA256 over the raw body |
| NOWPayments | Payment creation | IPN callback with `payment_id` | HMAC-SHA512 over the sorted JSON body |

<img src="docs/assets/divider.svg" width="100%" alt=""/>

<a id="how-disbursements-work-all-providers"></a>

## <img src="docs/assets/icons/arrow-up.svg" width="30" height="30" align="top" alt=""/> How disbursements work (all providers)

```mermaid
sequenceDiagram
    autonumber
    participant U as User
    participant WS as Wallet Service
    participant P as Payment Provider
    participant DB as MongoDB

    U->>WS: POST /disbursements
    WS->>DB: Debit wallet (USD), record disbursement as PENDING
    WS->>P: Initiate payout (B2C, Stripe Connect payout, PayPal Payouts, Transfer, etc.)
    P-->>WS: Accepted / queued

    Note over WS,P: Provider processes the payout asynchronously

    P->>WS: Webhook / ResultURL callback
    alt Success
        WS->>DB: Mark disbursement SUCCESS
    else Failure
        WS->>DB: Mark disbursement FAILED, reverse the debit
    end
    WS->>U: Email confirmation
```

This same shape covers M-Pesa B2C/B2Pochi/B2B, Stripe Connect payouts, PayPal Payouts, Flutterwave Transfers, and NOWPayments payouts. The wallet is debited optimistically at initiation and only ever refunded if the provider later reports failure, never left in an ambiguous state.

### Example integration: C2B Hakikisha name lookup

A concrete example of the `/internal/**` API in action, beyond deposits and disbursements: the sibling **C2B Hakikisha** service (Safaricom's M-Pesa name-lookup API) polls this service's `GET /internal/accounts` endpoint to keep its own copy of M-Pesa and Pochi phone numbers in sync, then answers Safaricom's name-lookup requests entirely from its own local database. This service is never called synchronously in that hot path.

```mermaid
sequenceDiagram
    autonumber
    participant W as Wallet Service
    participant S as C2B Hakikisha Service
    participant DB as MongoDB
    participant SAF as Safaricom

    loop On startup and every N minutes
        S->>W: GET /internal/accounts (paged, X-Internal-Api-Key)
        W-->>S: Accounts with M-Pesa numbers
        S->>DB: Upsert accounts, remove stale ones
    end

    SAF->>S: POST /oauth2/v1/generate (Basic Auth)
    S-->>SAF: access_token and expires_in
    SAF->>S: POST /api/v1/c2b/hakikisha/name-lookup (Bearer)
    S->>DB: Find by normalised M-Pesa number
    S-->>SAF: accountName
```

<img src="docs/assets/divider.svg" width="100%" alt=""/>

<a id="currency-and-ledger-model"></a>

## <img src="docs/assets/icons/receipt.svg" width="30" height="30" align="top" alt=""/> Currency and ledger model

- **USD is the only currency a `Wallet` document ever stores.** Conversion happens once, at the point money enters or leaves the system, using the exchange rate in effect at that moment. Admin reporting never has to reconcile mixed-currency totals.
- **Exchange rates** are sourced from the [Frankfurter API](https://www.frankfurter.app/) (ECB reference rates), refreshed on a schedule, and cached in Redis (fast path) and MongoDB (durable fallback and historical record)  -  160+ pairs tracked.
- **Every revenue-generating operation**  -  gateway disbursement commissions, internal transfer commissions, and direct payment revenue  -  is recorded as a `CompanyLedgerEntry`, always normalized to USD, powering the admin financial reports.
- **Idempotency**: every deposit, disbursement, transfer, and payment carries a `reference`, either caller-supplied or an auto-generated UUID, checked before any money movement happens.

<img src="docs/assets/divider.svg" width="100%" alt=""/>

<a id="configuration-reference"></a>

## <img src="docs/assets/icons/sliders.svg" width="30" height="30" align="top" alt=""/> Configuration reference

Every setting lives in `src/main/resources/application.yml` and can be overridden by an environment variable or `.env`.

| Environment variable | Default | Required | Description |
|---|---|---|---|
| `MONGODB_URI` | `mongodb://localhost:27017/garbigo-wallet` | no | MongoDB connection string. |
| `REDIS_HOST` / `REDIS_PORT` | `localhost` / `6379` | no | Redis connection for exchange-rate caching and rate limiting. |
| `JWT_SECRET` | dev default | **yes in production** | Must match every other Garbigo service validating the same tokens. |
| `INTERNAL_API_KEY` | none | **yes** | Shared secret every Garbigo microservice presents as `X-Internal-Api-Key` when calling this service's `/internal/**` endpoints, and this service presents when calling out to `auth-service`. |
| `AUTH_SERVICE_URL` | `http://localhost:8080` | no | Base URL of the auth-service used for user detail lookups. |
| `RATE_LIMIT_REQUESTS_PER_MINUTE` | `60` | no | Token-bucket capacity per client. |
| `MPESA_CONSUMER_KEY` / `MPESA_CONSUMER_SECRET` | none | **yes** | Daraja app credentials. |
| `MPESA_SHORTCODE` / `MPESA_PASSKEY` | none | **yes** | STK Push shortcode and passkey. |
| `MPESA_CALLBACK_URL` | none | **yes** | Public HTTPS URL for the STK Push callback. |
| `MPESA_B2C_*` / `MPESA_B2B_*` / `MPESA_POCHI_*` | none | **yes, per channel used** | Initiator name/password, shortcode, and result/timeout URLs per disbursement channel. |
| `STRIPE_SECRET_KEY` | none | **yes** | Stripe API secret key. |
| `STRIPE_WEBHOOK_SECRET` | none | **yes** | Platform webhook signing secret. |
| `STRIPE_CONNECT_WEBHOOK_SECRET` | none | yes, if using Stripe Connect payouts | Separate webhook destination for connected-account payout events. |
| `PAYPAL_CLIENT_ID` / `PAYPAL_CLIENT_SECRET` | none | **yes** | PayPal REST app credentials. |
| `PAYPAL_WEBHOOK_ID` | none | **yes** | Required for PayPal's Verify Webhook Signature API. |
| `FLUTTERWAVE_CLIENT_ID` / `FLUTTERWAVE_CLIENT_SECRET` | none | **yes** | Flutterwave v4 app credentials. |
| `FLUTTERWAVE_WEBHOOK_SECRET_HASH` | none | **yes** | Key used to HMAC-verify the `flutterwave-signature` header. |
| `NOWPAYMENTS_API_KEY` | none | **yes** | NOWPayments API key. |
| `NOWPAYMENTS_IPN_SECRET` | none | **yes** | IPN callback signature secret. |
| `COMMISSION_INTERNAL_TRANSFER_RATE` | `0.01` | no | Commission rate on wallet-to-wallet transfers. |
| `COMMISSION_GATEWAY_RATE` | `0.03` | no | Commission rate on gateway-bound disbursements. |
| `EXCHANGE_RATE_REFRESH_INTERVAL_MS` | `1200000` (20 min) | no | How often previously-used currency pairs are refreshed. |
| `B2B_NOTIFICATION_RECIPIENTS` | none | no | Comma-separated admin/finance emails notified on every M-Pesa B2B outcome. |
| `FRONTEND_URL` | `http://localhost:3000` | no | Allowed CORS origin. |

The service **refuses to start** if `INTERNAL_API_KEY` is missing, by design.

<img src="docs/assets/divider.svg" width="100%" alt=""/>

<a id="api-reference"></a>

## <img src="docs/assets/icons/code.svg" width="30" height="30" align="top" alt=""/> API reference

Base URL (local): `http://localhost:8084`

The service exposes REST endpoints under four broad namespaces:

| Namespace | Auth | Purpose |
|---|---|---|
| `/wallet/**` | JWT | Wallet operations, transfers, linked payment methods |
| `/payments/**` | JWT + public webhooks | Payment initiation and provider webhook callbacks |
| `/disbursements/**` | JWT | Withdrawal/payout initiation |
| `/admin/**` | JWT (Admin/Finance/Operations roles) | Financial reporting, reconciliation, manual adjustments |
| `/internal/**` | Internal API Key | Service-to-service calls from other Garbigo microservices |

### `POST /payments/deduct`: deduct from the caller's own wallet

| | |
|---|---|
| **Header** | `Authorization: Bearer <JWT>` |

Request:

```json
{
  "amount": 5.00,
  "service": "AD_SUBSCRIPTION",
  "reference": "ad-sub-1758..."
}
```

Response (`200`):

```json
{
  "success": true,
  "message": "Payment processed",
  "data": {
    "success": true,
    "transactionId": "68f2a1b9c3d4e5f6a7b8c9d0",
    "message": "Payment successful"
  },
  "timestamp": "2026-09-19T14:22:01.123456"
}
```

### `POST /internal/payment`: deduct from a specified user's wallet

| | |
|---|---|
| **Header** | `X-Internal-Api-Key: <INTERNAL_API_KEY>` |

Request:

```json
{
  "userId": "6a1621d0bf15ee8cbe8f24b5",
  "amount": 5.00,
  "service": "AD_SUBSCRIPTION",
  "description": "August 2026 ad subscription",
  "initiatedBy": "PROPERTY_SERVICE",
  "reference": "ad-sub-1758..."
}
```

Response shape is identical to `/payments/deduct` above  -  both endpoints share the same underlying processing method.

### `POST /wallet/transfer`: wallet-to-wallet transfer

| | |
|---|---|
| **Header** | `Authorization: Bearer <JWT>` |

Request:

```json
{
  "amount": 100.00,
  "recipientAccountNumber": "recipient@example.com",
  "description": "Rent split"
}
```

### `GET /internal/accounts`: wallet-owner directory

| | |
|---|---|
| **Header** | `X-Internal-Api-Key: <INTERNAL_API_KEY>` |
| **Query** | `page` (default `0`), `size` (default `20`) |

Returns, per account: `userId`, `accountNumber`, `fullName`, `frozen`, `mpesaPhoneNumber`, `pochiPhoneNumber`, `paypalEmail`, `paypalConnectedEmail`, `stripeConnected`, `stripePayoutsEnabled`, `flutterwavePaymentMethodNetwork`, `flutterwavePaymentMethodPhone`, `createdAt`. Consumed by the sibling C2B Hakikisha service to keep its own M-Pesa/Pochi lookup table in sync.

<img src="docs/assets/divider.svg" width="100%" alt=""/>

<a id="testing-with-postman-or-curl"></a>

## <img src="docs/assets/icons/flask.svg" width="30" height="30" align="top" alt=""/> Testing with Postman or curl

```bash
BASE=http://localhost:8084
TOKEN="<a real JWT for a test user>"

# Deduct a payment from the caller's own wallet
curl -s -X POST "$BASE/payments/deduct" \
  -H "Authorization: Bearer $TOKEN" \
  -H "Content-Type: application/json" \
  -d '{"amount":5.00,"service":"AD_SUBSCRIPTION","reference":"ad-sub-test-1"}'

# Internal, service-to-service payment (no JWT)
curl -s -X POST "$BASE/internal/payment" \
  -H "X-Internal-Api-Key: $INTERNAL_API_KEY" \
  -H "Content-Type: application/json" \
  -d '{"userId":"<user id>","amount":5.00,"service":"AD_SUBSCRIPTION","initiatedBy":"PROPERTY_SERVICE","reference":"ad-sub-test-2"}'

# List saved accounts (consumed by C2B Hakikisha)
curl -s -H "X-Internal-Api-Key: $INTERNAL_API_KEY" "$BASE/internal/accounts?page=0&size=20"
```

**Collection variables worth saving in Postman:** `base_url_wallet`, `internal_api_key`, `jwt_token`, `test_user_id`, `test_recipient_email`.

<img src="docs/assets/divider.svg" width="100%" alt=""/>

<a id="admin-and-financial-reporting"></a>

## <img src="docs/assets/icons/gear.svg" width="30" height="30" align="top" alt=""/> Admin and financial reporting

Beyond the core wallet API, the service exposes a dedicated admin surface (role-gated: `ADMIN`, `FINANCE`, `OPERATIONS`):

| Capability | What it answers |
|---|---|
| **Daily finance report** | Deposits, disbursements, transfers, and payment volume for a given day, plus that day's commission and direct-revenue breakdown, all in USD. |
| **System summary** | All-time platform totals: cumulative volume per transaction type, total commission revenue, total direct payment revenue since launch. |
| **Balance overview** | Total wallet liability across every user, plus which wallets have which payment methods linked. |
| **Gateway reconciliation** | A paginated, filterable audit trail of every M-Pesa API operation, including which never received a ResultURL callback and need manual follow-up. |
| **Manual wallet adjustments** | Admin-initiated balance corrections, fully audit-logged as their own ledger entry type, never a silent database edit. |

Every figure is normalized to USD, even where the underlying stored records span multiple provider currencies or predate a currency-handling fix.

<img src="docs/assets/divider.svg" width="100%" alt=""/>

<a id="data-model"></a>

## <img src="docs/assets/icons/database.svg" width="30" height="30" align="top" alt=""/> Data model

The `Wallet` document (one per user) carries the fields most integration partners need:

| Field | Purpose |
|---|---|
| `userId` / `accountNumber` | The owning user's ID and email. |
| `balance` / `currency` | Always USD. |
| `frozen` | A frozen wallet cannot send or receive money. |
| `mpesaPhoneNumber` / `pochiPhoneNumber` | Linked M-Pesa numbers, kept as two genuinely distinct fields. |
| `paypalEmail` / `paypalConnectedEmail` | Manually-entered payout email versus PayPal-vault-confirmed email  -  deliberately distinct. |
| `stripeConnectedAccountId` / `stripePayoutsEnabled` | Stripe Connect linkage and payout eligibility. |
| `flutterwavePaymentMethodNetwork` / `flutterwavePaymentMethodPhone` | Saved Flutterwave mobile-money payment method. |

<img src="docs/assets/divider.svg" width="100%" alt=""/>

<a id="going-live"></a>

## <img src="docs/assets/icons/rocket.svg" width="30" height="30" align="top" alt=""/> Going live

1. **Expose the service over HTTPS.** Every provider's webhook/callback URL must be a real, publicly reachable HTTPS endpoint.
2. **Register each provider's webhook destination** against this service's `/payments/**` callback paths (see [Architecture](#architecture)).
3. **Set strong secrets** for `JWT_SECRET` and `INTERNAL_API_KEY`, identical across every Garbigo service that needs them, kept outside git.
4. **Confirm every provider's sandbox flow end-to-end** before flipping to production credentials  -  a deposit, a disbursement, and their respective webhook deliveries.
5. **Restrict `/admin/**` and `/internal/**`** at the network layer where possible, in addition to their existing role/API-key checks.

<img src="docs/assets/divider.svg" width="100%" alt=""/>

<a id="security-notes"></a>

## <img src="docs/assets/icons/shield.svg" width="30" height="30" align="top" alt=""/> Security notes

- **JWT authentication** for all end-user-facing endpoints, validated against the platform's shared secret.
- **Internal API key authentication** (`X-Internal-Api-Key`) for service-to-service calls, kept entirely separate from user JWTs so the two trust boundaries never mix.
- **Webhook signature verification** on every payment provider callback  -  HMAC-SHA256 (Flutterwave), HMAC-SHA512 (NOWPayments), PayPal's Verify Webhook Signature API, and Safaricom's IP-allowlisted ResultURL model  -  before any transaction is trusted.
- **Role-based access control** on admin/finance endpoints (`ADMIN`, `FINANCE`, `OPERATIONS`).
- **Rate limiting** via a token-bucket algorithm to guard against abuse.
- **Stateless sessions**  -  no server-side session state, fully horizontally scalable.

<img src="docs/assets/divider.svg" width="100%" alt=""/>

<a id="project-structure"></a>

## <img src="docs/assets/icons/folder.svg" width="30" height="30" align="top" alt=""/> Project structure

```
garbigo-wallet-service/
├── src/main/java/com/garbigo/wallet/
│   ├── config/          # Security, Redis, Mongo, Feign, Rate Limiting
│   ├── client/           # Feign clients for auth-service integration
│   ├── controller/       # REST controllers
│   ├── service/          # One service per payment provider + core wallet logic
│   ├── dto/              # Request/response DTOs
│   ├── security/         # JWT & internal API key filters
│   ├── filter/           # Servlet filters (callback request logging, etc.)
│   └── GarbigoWalletApplication.java
├── src/main/resources/
│   └── application.yml
└── pom.xml
```

<img src="docs/assets/divider.svg" width="100%" alt=""/>

<a id="console-and-postman"></a>

## <img src="docs/assets/icons/terminal.svg" width="30" height="30" align="top" alt=""/> Console and Postman

**Console.** Start the service and open <http://localhost:8084/console/>. It is one static page with ten themes, a live health check, an endpoint explorer built from this service's controllers and panels for the common tasks. The console covers balances, deposits, disbursements, transfers, the ledger, gateway balances and reconciliation. Stripe card deposits open the hosted page under `/pay/`. It also simulates the wallet screen of the Flutter app. A standalone copy in `test-client/wallet-console.html` opens without the service running.

**Postman.** Import both files from [`postman/`](postman/): `garbigo-wallet-service.postman_collection.json` and `garbigo-wallet-local.postman_environment.json`. Fill in the blank credentials in the environment. They are blank on purpose and must never be committed.

**CORS.** Browser calls from any `localhost` or `127.0.0.1` port are accepted, which covers `flutter run -d web-server` and the console. Add other origins with `CORS_ALLOWED_ORIGINS` (comma separated).

**Ports used locally.**

| Service | Port |
|---|---|
| Auth | 8080 |
| Collection | 8081 |
| Messenger | 8082 |
| Wallet | 8084 |
| C2B Hakikisha | 8090 |

<img src="docs/assets/divider.svg" width="100%" alt=""/>

<a id="troubleshooting"></a>

## <img src="docs/assets/icons/bug.svg" width="30" height="30" align="top" alt=""/> Troubleshooting

<details>
<summary><b>A provider's callback silently gets no response, with zero application logs</b></summary>

Check that the exact callback path is registered in all three places every provider path must appear: `SecurityConfig`'s `permitAll()` matcher lists, `WebConfig`'s rate-limiter exclude list, and `CallbackRequestLoggingFilter.CALLBACK_PATHS`. Missing any one of these produces exactly this failure mode  -  invisible everywhere except the provider's own retry logs.
</details>

<details>
<summary><b>M-Pesa token generation keeps failing at startup</b></summary>

Check for `SocketTimeoutException` in the logs  -  this usually means the Daraja OAuth endpoint is unreachable, not a code bug. The cached token (if one already exists) is still used for real API calls until it actually expires; only the proactive background refresh is affected in the meantime.
</details>

<details>
<summary><b>A disbursement stays PENDING indefinitely</b></summary>

Confirm the provider's webhook destination is actually configured on their dashboard (this is a common gap for PayPal Payouts specifically, since it requires a separate webhook registration from order-capture events). Use the admin Gateway Reconciliation report to check for M-Pesa operations with no ResultURL response.
</details>

<details>
<summary><b>Exchange rates look stale</b></summary>

Check `EXCHANGE_RATE_REFRESH_INTERVAL_MS` and the scheduled job's own logs (`Exchange rate refresh complete: N refreshed, M failed`). Rates are refreshed proactively for every previously-used currency pair, not fetched cold on the request path.
</details>

<img src="docs/assets/divider.svg" width="100%" alt=""/>

<a id="roadmap-ideas"></a>

## <img src="docs/assets/icons/compass.svg" width="30" height="30" align="top" alt=""/> Roadmap ideas

Real, currently-known gaps and follow-ups, not commitments:

- [ ] NOWPayments payout IP whitelisting (blocked upstream by a broken reCAPTCHA on their dashboard)
- [ ] PayPal Payouts webhook destination not yet configured in the PayPal dashboard  -  payouts currently rely on manual reconciliation
- [ ] Stripe EUR deposits are labeled EUR but not yet actually converted before crediting the USD wallet
- [ ] Flutterwave disbursements still record native currency rather than USD, so same-day cross-provider admin totals can be mixed
- [ ] All-time system summary currently fetches every record rather than using an aggregation pipeline  -  fine at current volume, worth revisiting as it grows
- [ ] Shared token store (for example Redis) for horizontally-scaled M-Pesa token management
- [ ] Automated end-to-end test coverage for every disbursement channel and webhook path

<img src="docs/assets/divider.svg" width="100%" alt=""/>

<a id="contributing"></a>

## <img src="docs/assets/icons/git.svg" width="30" height="30" align="top" alt=""/> Contributing

1. Fork the repository and create a branch: `git checkout -b feature/short-name`.
2. Make the change and keep it small and focused. Match the style of the code around it.
3. Build before you push. For the Java services run `./mvnw -q -DskipTests compile`; for the Flutter app run `flutter analyze`.
4. Write a commit message that says what changed and why, in the imperative: `Add route optimisation to collector trips`.
5. Open a pull request against `main` and describe how you tested it.

Never commit secrets. Keep keys in `.env` files that are ignored by git, and share only the `.env.example` template.

<img src="docs/assets/divider.svg" width="100%" alt=""/>

<a id="author"></a>

## <img src="docs/assets/icons/user.svg" width="30" height="30" align="top" alt=""/> Author

**Bill Graham Peacemaker**, Nairobi, Kenya. Backend and mobile engineer building the Garbigo smart waste platform.

[![GitHub](https://img.shields.io/badge/GitHub-peacemakerbill-181717?style=flat-square&logo=github&logoColor=white)](https://github.com/peacemakerbill)

Questions, bug reports and ideas are welcome as [issues](https://github.com/peacemakerbill/garbigo-wallet-service/issues).

<!-- deploy-kit:begin -->
## Deploy

Runs the same way on Coolify (self hosted), Docker Compose, Render, Heroku, Fly.io and Railway. The step by step guide is [deploy/README.md](deploy/README.md); every setting is in [deploy/env/production.env.example](deploy/env/production.env.example). To run all Garbigo services together on Coolify, use `deploy/platform` in the [garbigo-ai-service](https://github.com/peacemakerbill/garbigo-ai-service) repository.

```bash
docker compose up --build        # local
```
<!-- deploy-kit:end -->
