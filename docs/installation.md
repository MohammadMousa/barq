# Installation

## Prerequisites

JDK 17+, Maven, Docker with Compose, Flutter 3.44 with the Android SDK (for the apps). The repositories must sit
side by side because the apps depend on `barq_shared` by path:

```
git/
  barq/  barq_shared/  barq_customer/  barq_driver/  barq_admin/
```

```bash
for r in barq barq_shared barq_customer barq_driver barq_admin; do git clone https://github.com/MohammadMousa/$r.git; done
```

## Backend and dashboard

```bash
cd barq
cp .env.example .env        # fill in the values you need
docker compose up -d --build
curl http://localhost:8083/api/public/config
../barq_admin/scripts/deploy.sh      # dashboard http://localhost:5001
```

The database schema is created by Flyway at startup. Sign in to the dashboard with the administrator set in `.env`
(`BARQ_BOOTSTRAP_ADMIN_USERNAME` / `_PASSWORD`). Customer and driver sign-in needs a Telegram bot token
(`BARQ_TELEGRAM_BOT_TOKEN`, see [authentication.md](authentication.md)).

## Apps

```bash
cd barq_customer      # or barq_driver
flutter pub get
flutter run                                   # emulator, backend on this machine
flutter run --dart-define=BARQ_API_URL=http://<LAN address>:8083   # real phone
```

Configuration variables are described in [development.md](development.md).
