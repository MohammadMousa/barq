# Deployment

## Containers

`docker compose up -d --build` starts MySQL 8 (volume `mysql_data`, bound to `127.0.0.1:3309`) and the backend (port
8083). The dashboard is a separate nginx container built from `barq_admin` (`scripts/deploy.sh`, port 5001).

| Variable | Meaning |
|---|---|
| `BARQ_PUBLIC_URL` | the server's address as a phone sees it (payment return) |
| `BARQ_CORS_ORIGINS` | dashboard origins allowed to call the API (default `http://localhost:5001`) |
| `BARQ_TELEGRAM_BOT_TOKEN` | phone sign-in; one bot per running server |
| `BARQ_BOOTSTRAP_ADMIN_USERNAME`, `_PASSWORD` | first administrator, used only while none exists |
| `STRIPE_*`, `MYFATOORAH_*` | payment accounts |
| `BARQ_OSRM_URL`, `BARQ_GEOCODING_URL` | routing and address search servers |
| `DB_HOST`, `DB_PORT`, `DB_PASSWORD` | database |

The dashboard reads the API address from `web/config.json` when the page loads.

## Before going to production

- Serve everything over HTTPS (release apps refuse plain HTTP).
- Use your own routing, geocoding and map-tile servers; the public ones are for development.
- Use production payment keys and register the webhooks.
- Run one backend instance only.
- Back up the database (driver documents are stored in it).
- Review the seeded fares, debt limits and country, which are placeholders.
