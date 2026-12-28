# Development

Tools: JDK 17+, Maven, Docker Compose, Flutter 3.44 with the Android SDK.

## Run

`cp .env.example .env`, fill it, `docker compose up -d --build`. Containers: `barq` (8083), `barq-mysql-1` (3309,
this machine only), `barq-portal` (5001, from `../barq_admin`).

| `.env` | Use |
|---|---|
| `BARQ_TELEGRAM_BOT_TOKEN` | phone sign-in. A bot of Barq's own: two servers sharing one get HTTP 409 |
| `BARQ_BOOTSTRAP_ADMIN_USERNAME`, `_PASSWORD` | first administrator |
| `STRIPE_SECRET_KEY`, `STRIPE_WEBHOOK_SECRET`, `MYFATOORAH_API_KEY`, `MYFATOORAH_BASE_URL` | test accounts |
| `BARQ_PUBLIC_URL` | this server as a phone reaches it, for returning from a payment page |

Administration without the dashboard: `scripts/admin.sh`.

## Test

`docker compose up -d mysql && mvn test`. Tests use the database `barq_test`, a stand-in Telegram, fake payment
servers (`PaymentFlowTest`) and no routing server. `RideFlowTestSupport` has the helpers (signed-in people, approved
driver, a driven trip) and switches the scheduled delivery and polling jobs off.

To try a **real** provider in test mode, write a temporary test extending `RideFlowTestSupport` that reads the keys
from the environment, fixes `server.port` and `barq.public-url`, prints the checkout address and calls
`payments.poll()` until paid. Pay with the provider's published test card, then delete the test.

For a manual end-to-end run without touching the dev data, start the jar on another port with its own database
(`createDatabaseIfNotExist=true`), `SPRING_FLYWAY_LOCATIONS=filesystem:db/migrations` and no bot token.

## Real phone

Phone and computer on the same network; `adb devices` shows the phone.

```bash
flutter build apk --debug --dart-define=BARQ_API_URL=http://<LAN address>:8083
adb install -r build/app/outputs/flutter-apk/app-debug.apk
```

## Settings worth knowing

- `barq.sign-in.fixed-code-prefix` and `barq.sign-in.fixed-code`: numbers starting with the prefix sign in with the fixed code and need no Telegram (for a staging system; empty = off).
- `barq.audit.sign-ins` (default true): record administrator sign-ins in the audit log.
- `barq.auth.login-attempts-per-username` and `...-per-address` (5 and 20 per 15 minutes): raise them where one address signs in often.
- `barq.payments.simulated` (default false): true leaves out the Stripe and MyFatoorah beans, so another `PaymentProvider` can be supplied.
- `countries.timezone`: reports (peak hours, weeks) use the country's own time zone.

## Traps

- `docker compose build` downloads Maven libraries: on a "name resolution" failure, run it again.
- The development machine's DNS has been unreliable (`api.stripe.com` resolving half the time). A "payment service is
  not answering" error may be that.
- The running container does not change until `docker compose up -d --build barq` succeeds.
- Public OSM tiles, the OSRM demo and public Nominatim are for development only.

## Operating a server

- **Backups:** `scripts/backup.sh [keep]` writes a compressed, consistent dump of the whole database (money, documents) to
  `backups/` (git-ignored) and keeps the newest `keep` (14). `scripts/backup.sh restore <file>` replaces the database after asking.
  Run it nightly from cron and copy `backups/` off the machine. A restore was not tried on production data.
- **Health and metrics:** the API serves `/actuator/health` (with `/liveness`, `/readiness`) and Prometheus metrics at
  `/actuator/prometheus` on a separate port, only when `BARQ_MANAGEMENT_PORT` is set (8081 in docker-compose, which does not publish
  it). Reach it from another container; never expose it to the internet.
- **Rate limits:** `RequestLimitFilter` limits what one address can ask without signing in (240 a minute; 60 for shared trip links).
  Signed-in calls and webhooks are not counted; sign-in has its own limits. Settings `barq.rate-limit.*`. Behind a reverse proxy
  set `server.forward-headers-strategy=framework`, or every visitor looks like the proxy.
- **Spring Boot:** 4.2.1 (Spring Framework 7, Jackson 3; was 3.2.5). JSON code uses `tools.jackson.*` (annotations stay in
  `com.fasterxml.jackson.annotation`); Jackson 3 throws unchecked exceptions and writes a SQL `DATE` as a full instant, so a date
  column is returned as text (`CAST(... AS CHAR)`). Tests mock with `@MockitoBean`. Actuator health and metrics need
  `BARQ_MANAGEMENT_PORT`.
