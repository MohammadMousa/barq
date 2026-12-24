# API overview

JSON over HTTP, `Authorization: Bearer <token>`, errors as `{error, message}`. Live updates over `ws://host:8083/ws`.

| Area | Prefix | Document |
|---|---|---|
| Sign-in, profile, public config | `/api/auth`, `/api/me`, `/api/public` | [authentication.md](authentication.md) |
| Customer: estimate, requests, offers, trips, pay | `/api/customer` | [rides.md](rides.md) |
| Driver: vehicle, documents, availability, offers, trips, wallet, earnings | `/api/driver` | [rides.md](rides.md) |
| Administration: overview, insights, drivers, customers, trips, finance, payments, configuration, audit | `/api/admin` | [rides.md](rides.md) |
| Notifications (list, and the live `notification.new` event) | `/api/notifications`, `/ws` | [rides.md](rides.md) |
| Payment return and webhooks | `/api/payments` | [rides.md](rides.md) |
