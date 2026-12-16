# Barq — Backend

Spring Boot REST API for Barq, a ride-hailing and parcel delivery marketplace where drivers compete on price.
One deployment is one marketplace (not multi-tenant).

Documentation: [docs/](docs/README.md).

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
