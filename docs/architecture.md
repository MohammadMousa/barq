# Architecture

Java 17, Spring Boot, MySQL 8, Flyway, `JdbcTemplate` (no JPA). Plain controllers → services → SQL.

## Packages (`src/main/java/com/barq`)

| Package | Holds |
|---|---|
| `auth`, `auth/otp`, `auth/telegram` | sessions (opaque bearer tokens, stored hashed), admin login, one-time codes (`OtpCodes`, `OtpChannel`), Telegram bot sign-in and alerts |
| `config` | settings, countries, payment methods, feature flags (`FeatureFlags`), public config, CORS |
| `ride` | `MarketplaceService` (requests, offers, acceptance, expiry), `TripService` (trip states, codes, cancel, cash), fares, routes |
| `driver` | driver profile, availability, location, documents and review, earnings by day |
| `ledger` | the driver wallet: every money movement |
| `payment` | provider interface, Stripe, MyFatoorah, checkout/verify/refund, webhooks, the return page (`PaymentPage`, with the bundled Readex Pro and IBM Plex Sans Arabic fonts) |
| `geo` | `Maps` (what the code uses for routes, addresses, coordinates) over `MapsProvider` (OpenStreetMap adapter) |
| `integration` | how outside services are called (`Integrations`: timeouts, retries, error categories, log line), webhook once-only (`WebhookEvents`), email (`email/`), the integrations health page |
| `notify` | stored notifications and their delivery |
| `pages` | policy pages (terms, privacy, FAQ...): drafts, versions, the sandboxed public page |
| `rating` | ratings both ways |
| `realtime` | the `/ws` socket and `Events` |
| `admin`, `audit` | dashboard reads and configuration writes, insights (`InsightsService`), audit log (action code, subject, amount, note) |
| `common` | errors (`ApiException` → `{error,message}`), phone numbers, rate limit, deadlock retry |

## Data

`users` + `user_roles` (one phone can be customer and driver) · `sessions` · `telegram_links` ·
`driver_profiles`, `driver_presence`, `driver_documents` · `ride_requests` (+ `request_stops`) → `offers` → `trips` (`trip_events`,
`trip_locations`) · `ledger_entries` · `payments` → `refunds` · `webhook_events` · `page_versions` · `ratings` · `notifications` · `audit_log` ·
configuration: `settings`, `countries`, `fare_rules`, `payment_methods`, `country_payment_methods`,
`vehicle_types`, `parcel_categories`, `document_types`.

## States

- Request: `OPEN` → `ASSIGNED` | `CANCELLED` | `EXPIRED`
- Offer: `PENDING` → `ACCEPTED` | `REJECTED` | `EXPIRED` | `WITHDRAWN`
- Trip: `DRIVER_ASSIGNED` → `DRIVER_EN_ROUTE` → `DRIVER_ARRIVED` → `IN_PROGRESS` → `COMPLETED`; or `CANCELLED`
- Driver: `PENDING`, `APPROVED`, `REJECTED`, `SUSPENDED`, `NEEDS_INFO`
- Payment: `INITIATED` → `PROCESSING` → `PAID` | `FAILED`; then `PARTIALLY_REFUNDED` / `REFUNDED`

A driver's `/current` trip also includes a completed **cash** trip whose cash is not confirmed.

## Invariants

- One open request and one running trip per customer, one running trip per driver: unique keys on generated columns.
- One payment in progress per trip (`uq_payment_open`).
- Retries are safe: `Idempotency-Key` on requests, unique keys on ledger entries and refunds.
- Commission rate and payment method are copied onto the trip when the offer is accepted.
- Ledger rows cannot be updated or deleted (database triggers). Balance = every entry except `CASH_COLLECTED`;
  negative means the driver owes the platform. Cash trip: commission debit. Online trip: fare credit and commission debit.
- Locking: driver profile row first, then the request row. Wrap such transactions in `Deadlocks.retry`, called from
  outside the transaction.
- `Events` are sent after commit and are only hints; apps re-read `/current`.
- A notification is written in the same transaction as what it reports and delivered later by a job.
- Calls to payment providers are made outside database transactions.

## Scheduled jobs

Expire requests/offers (5 s) · deliver notifications (2 s) · poll open payments (15 s) · socket sweep (30 s).

## How to add

- **Setting:** insert in a new migration; validate it in `ConfigAdminService`; label it (and give choices) in
  `barq_admin/lib/pages/settings.dart`; read it with `SettingsRepository.value`.
- **Any provider** (payments, maps, email, code channel): see [integrations.md](integrations.md).
- **Payment provider:** implement `PaymentProvider`; add rows to `payment_methods` and `country_payment_methods`; name
  it in `barq_shared` `paymentName`. `PaymentMethods` offers it only when `configured()`.
- **Notification:** add to `NotificationType` (en, ar), to `notificationText` in `barq_shared`, and the strings.
- **Error code:** throw `ApiException`; map it in `errorText` (`barq_shared/lib/src/ui.dart`).
- **Country:** rows in `countries`, `fare_rules`, `country_payment_methods`; then `active_country`.
