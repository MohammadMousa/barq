# Barq — Backend

Spring Boot 4 REST API for Barq, a ride-hailing and parcel delivery marketplace where drivers compete on price.
One deployment is one marketplace (not multi-tenant).

Documentation: [docs/](docs/README.md).

[![Barq demo: a ride and a parcel from request to payment](https://img.youtube.com/vi/KdCxQNa-VtM/maxresdefault.jpg)](https://youtu.be/KdCxQNa-VtM)

Watch the demo: a ride and a parcel, from the customer's price to the driver's wallet.

## What it does

- **Marketplace:** a customer proposes a price for a ride or a parcel, nearby drivers offer, the customer picks one. Trips run through start code, live location, cancellation rules and ratings both ways.
- **Payment:** cash, or online through Stripe (cards) and MyFatoorah (mada, Apple Pay). The customer chooses the method with the request. Only the provider's own answer marks a trip paid; refunds can be partial or full. The page a customer returns to after paying is in the customer's language, with dark mode.
- **Booking for later and stops:** a ride can be booked up to a week ahead and opens to drivers shortly before pickup, and a ride can have up to three stops between pickup and destination. Both are switched on or off in the dashboard, like bidding, cash and online payment.
- **Trip sharing and SOS:** a customer shares a link that follows the trip on a web page without showing phone numbers or fares; customer or driver can raise an SOS that alerts the administrators by email (and Telegram, if configured) and is resolved in the dashboard.
- **Driver documents:** each document carries an expiry date set on approval; drivers are warned before it runs out, and an expired required document sends the driver back to be reviewed.
- **Policy pages:** terms, privacy, FAQ and others, written or uploaded as HTML in the dashboard, previewed on desktop and phone, and shown in both apps.
- **Driver wallet:** an append-only ledger of cash collected, commission, settlements and payouts, and a driver earnings view by day, week and month with the cash and online split.
- **Insights for the owner:** peak hours, how people pay, top drivers, why trips are cancelled, and commission by week.
- **Audit log:** every administrative action is recorded as a code with who and what it concerned, worded by the dashboard in Arabic or English.
- **Notifications:** saved with the change that causes them, shown in the apps live, and optionally sent through Telegram.
- **Arabic and English** everywhere, with the country, currency, payment methods and rules as configuration.

## Screenshots

| Customer | Driver | Dashboard |
|---|---|---|
| ![Offers](https://raw.githubusercontent.com/MohammadMousa/barq_customer/main/docs/screenshots/01_offers.png) | ![Requests](https://raw.githubusercontent.com/MohammadMousa/barq_driver/main/docs/screenshots/01_requests.png) | ![Overview](https://raw.githubusercontent.com/MohammadMousa/barq_admin/main/docs/screenshots/01_overview.png) |

More in each app repository's README.

## Running locally

```bash
cp .env.example .env   # bot token, first administrator, payment test keys
docker compose up -d --build
curl http://localhost:8083/api/public/config
```

API on 8083, MySQL on 3309, dashboard (`../barq_admin`) on 5001. More in [docs/development.md](docs/development.md).

## Repositories

| Repository | What |
|---|---|
| [barq](https://github.com/MohammadMousa/barq) (this one) | Backend, database migrations, all project docs |
| [barq_customer](https://github.com/MohammadMousa/barq_customer) | Customer app (Flutter, Android), with screenshots |
| [barq_driver](https://github.com/MohammadMousa/barq_driver) | Driver app (Flutter, Android), with screenshots |
| [barq_admin](https://github.com/MohammadMousa/barq_admin) | Administration dashboard (Flutter web), with screenshots |
| [barq_shared](https://github.com/MohammadMousa/barq_shared) | Flutter package used by both apps; keep it in the folder next to the others |

The backend has no user interface of its own; the screenshots above come from the apps.
