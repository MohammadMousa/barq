# Integrations

How Barq talks to outside services, and how to add one. Version 2, Phase 2 (spec section 22). The rule: business code
(requests, offers, trips, money) depends on an interface or on a small facade, never on a provider class. A provider is one
adapter class, chosen by configuration.

## The pieces

| Need | Business code uses | Interface | Adapters today | Chosen by |
|---|---|---|---|---|
| Online payment | `PaymentService`, `PaymentMethods` | `PaymentProvider` | `StripeProvider`, `MyFatoorahProvider` | rows in `payment_methods` and `country_payment_methods` (an administrator switches a method on for a country); an adapter is offered only when `configured()` |
| Maps | `Maps` | `MapsProvider` | `OsmMapsProvider` (OSRM routes, Nominatim addresses) | `barq.maps.provider` (`BARQ_MAPS_PROVIDER`, default `osm`) |
| Sign-in code | `TelegramSignInService` + `OtpCodes` | `OtpChannel` | `TelegramOtpChannel` | (one channel today) |
| Email | `EmailService` | `EmailProvider` | `SmtpEmailProvider` | `barq.email.provider` (`BARQ_EMAIL_PROVIDER`, default `smtp`) |
| Push message | `NotificationService` | `PushProvider` | `TelegramPush` | (one provider today) |

Feature flags (`FeatureFlags`, settings `feature_*`) switch capabilities on and off without code: bidding, cash payment,
online payment, scheduled rides, multiple stops. See [rides.md](rides.md).

Not built on purpose (spec 22): SMS, identity verification, file-storage abstraction (driver documents stay in the
database), mock providers, any country-specific service. The interfaces make them possible later; nothing pretends
to be one.

## Calling an outside service

Every remote call goes through `Integrations.call(provider, operation, attempts, action)` (`integration/Integrations.java`):

- **Timeouts**: `Integrations.template(connectMs, readMs)`; each adapter reads
  the Spring properties `barq.integration.<provider>.connect-timeout-ms` and `.read-timeout-ms` (`stripe`, `myfatoorah`,
  `osrm`, `nominatim`), for example `-Dbarq.integration.stripe.read-timeout-ms=15000` in `JAVA_TOOL_OPTIONS`.
- **Retries**: only for a transient failure (timeout, unreachable, 429, 5xx) and only up to `attempts`. Pass `1` for a call
  that is not safe to repeat. Stripe writes carry an idempotency key, so they are repeated; MyFatoorah creation and refunds are not.
- **Error categories**: `TIMEOUT`, `UNREACHABLE`, `RATE_LIMITED`, `PROVIDER_ERROR`, `REJECTED`, `BAD_RESPONSE`, in `CallFailed`
  (which carries the provider's HTTP status, never its body or the address called).
- **Log line**: `provider=… op=… outcome=OK|FAILED category=… status=… attempt=… ms=…`, with the request's correlation id
  (`[cid]`, the `X-Correlation-Id` header). No keys, bodies, amounts, codes or addresses.
- **Health**: `GET /api/admin/integrations/health` lists each integration as `UP`, `DOWN` or `OFF` (not configured) and
  the `recentCalls` (last success, last failure and its category) since the server started. It reads configuration and
  memory only; it calls no provider.

An integration failing must not break unrelated work: adapters turn a failure into the interface's own "could not" answer
(for example `Check.UNKNOWN`, `Refunded.UNKNOWN`, `MapsProvider.Unavailable`, email simply not sent).

## Webhooks and payments

- `WebhookEvents.once(provider, eventKey, work)` records an event and runs the work once; a repeat is ignored; if the work fails the
  record is removed so the provider's retry is processed. Stripe: the event id (signature checked with `STRIPE_WEBHOOK_SECRET`).
  MyFatoorah: a hash of the body. With `MYFATOORAH_WEBHOOK_SECRET` set, the `MyFatoorah-Signature` header is checked (v2 payment
  status: `Invoice.Id`, `Invoice.Status`, `Transaction.Status`, `Transaction.PaymentId`, `Invoice.ExternalIdentifier`, joined as
  `key=value,...`, HMAC-SHA256, base64) and a wrong or missing one gets 400; with none set (development) the call is accepted.
  Either way a webhook only makes the server ask the provider, whose answer alone marks a payment paid.
- Late payments: the 15-second poll stops after a day. `PaymentService.reconcile()` runs nightly (`barq.payments.reconcile-cron`,
  03:30) over unsettled online payments one to thirty days old, asks the provider, and settles any that were paid late
  (audit `PAYMENT_RECONCILED`).
- Telegram: `getMe` and `sendMessage` go through `Integrations.call` (provider `telegram`; the bot token is in every address, so
  errors keep no cause). The long poll stays outside it to keep the log readable.
- Starting a payment is idempotent: one open payment per trip (database), a unique reference per payment, and the reference
  is the provider's idempotency key. A refund carries the caller's `idempotencyKey`, repeated safely.
- The active payment provider for a country is the set of enabled methods in the configuration, not a code change.

## One-time codes

`OtpCodes` (code generation, 5-minute life, 5 wrong tries, 5 codes per phone per hour, only a hash kept) is independent of
delivery. An `OtpChannel` only delivers the text. Telegram needs a first handshake in the bot (the person shares their
number); a direct channel such as SMS would send straight to the number.

## Add a provider

1. **Write the adapter**: a `@Component` implementing the interface (table above) in the package of its area. Wrap every
   remote call in `Integrations.call` and map failures to the interface's own answer. Read keys from properties
   (`barq.<provider>.…`, from `.env`, never in code or logs). Make `configured()`/`available()` false when keys are missing.
2. **Choose it**: for maps and email set the `…provider` property to its `key()`. For payments add rows to
   `payment_methods` and `country_payment_methods` in a new migration, and its display name in `barq_shared` (`paymentName`).
3. **Pass the environment** through `docker-compose.yml` and list the variable in `.env.example` (empty).
4. **Tests**: a unit test of the adapter against a local stand-in server or recorded answers; the shared interface behaviour is
   already covered (`IntegrationsTest`, `MapsTest`, `EmailTest`, `PaymentFlowTest`).
5. **Document** it here (table) and in `status.md`.

## Email

Set `BARQ_SMTP_HOST`, `BARQ_SMTP_PORT`, `BARQ_SMTP_USERNAME`, `BARQ_SMTP_PASSWORD`, `BARQ_EMAIL_FROM`; `BARQ_EMAIL_ADMIN_TO`
(comma separated) names who is told when something needs an administrator. Templates are in `EmailTemplate` (English and
Arabic, `{name}` placeholders). Today one real use: a refund whose outcome the provider did not tell
(`REFUND_NEEDS_ATTENTION`). Users have no email address in Barq, so nothing is sent to customers or drivers.
In development: `docker compose --profile mail up -d`, `BARQ_SMTP_HOST=mailpit`, `BARQ_SMTP_PORT=1025`, and read the
mail at http://localhost:8025 (Mailpit catches it; nothing is delivered).
