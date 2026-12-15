# API: rides, parcels, payments and the rest

All calls need the session of the matching role. Errors are `{error, message}`.

## Flow

1. Driver saves the vehicle, an administrator approves it, the driver goes online.
2. Customer estimates, then creates a request with a proposed price.
3. Nearby drivers see it and offer a price (the proposed one = accepting it).
4. Customer accepts one offer: a trip exists, all other offers close.
5. Driver: en route, arrived, start with the customer's 4-digit code, complete, confirm cash.
6. Confirming the cash posts the commission to the driver's ledger as debt.

## Customer (`/api/customer`)

| Call | Body / notes |
|---|---|
| `GET /current` | `{request, offers, trip}`: everything needed to redraw the app |
| `POST /estimate` | `{pickup:{lat,lng}, dropoff:{lat,lng}}` → distance, duration, path, `suggestedFare`, `minPrice`, `maxPrice` |
| `POST /requests` | `{pickup, dropoff, pickupAddress?, dropoffAddress?, passengers?, notes?, price, paymentMethod?}`; header `Idempotency-Key` makes retries safe |
| `POST /requests/{id}/cancel` | |
| `POST /offers/{id}/accept` · `/reject` | accept answers with the trip |
| `GET /trips` · `/trips/{id}` | |
| `POST /trips/{id}/cancel` | while the trip says `canCancel` |
| `POST /trips/{id}/pay` | the payment page of a completed online trip |
| `GET /addresses?q=&language=` | place search |

## Driver (`/api/driver`)

| Call | Body / notes |
|---|---|
| `GET /current` | `{profile, online, blocked, trip, today, requests, ...}`; `today` is `{trips, earnings, currency}` for trips completed since midnight (server time), earnings after commission |
| `PUT /vehicle` | `{make, model, color, plate, seats}`; a change needs approval again |
| `PUT /availability` | `{online, lat, lng}` |
| `PUT /location` | `{lat, lng, accuracy?, heading?}`; send every few seconds while online |
| `POST /requests/{id}/offers` | `{price}`; replaces the driver's previous offer |
| `POST /offers/{id}/withdraw` | |
| `POST /trips/{id}/{action}` | `en-route`, `arrived`, `start` (`{code}`), `complete`, `confirm-cash`, `cancel` |
| `GET /trips` · `/wallet` | |

## Administrator (`/api/admin/drivers`)

| Call | Body |
|---|---|
| `GET /?status=PENDING` | |
| `POST /{id}/status` | `{status: APPROVED\|REJECTED\|SUSPENDED\|PENDING}` |
| `GET /{id}/wallet` | |
| `POST /{id}/settlements` | `{amount, note?, idempotencyKey}`: commission the driver paid |

## Live events

Open `ws://host:8083/ws`, send `{"type":"auth","token":"…"}`, wait for `{"type":"ready"}`.

Events: `request.new`, `request.closed`, `offer.new`, `offer.closed`, `trip.updated`, `driver.location`,
`profile.updated`. They are hints: after one, and after every reconnection, read `/current`.

## Rules

- A driver receives a request only when approved, online, seen within `location_stale_seconds`, within
  `search_radius_m`, with enough seats, no running trip, no unconfirmed cash and debt within the limit.
- One open request and one running trip per customer; one running trip per driver (enforced by the database).
- The commission rate is copied onto the trip when the offer is accepted.
- Ledger entries cannot be updated or deleted.
- Settings are in the `settings` and `fare_rules` tables. The seeded fares and debt limits are placeholders.

## Not yet

Parcels, driver documents, push notifications, ratings, online payment, configurable cancellation fees,
widening the search radius, administrator correction of a trip.

## Parcels

A request with `"service": "PARCEL"` and a `parcel` (category, size, description, recipient name and phone). It follows the
ride flow, except that pick-up needs no code and delivery needs the recipient's code
(`POST /api/driver/trips/{id}/complete` with `{"code": ...}`). The sender sees the code and passes it on.
Only vehicle types that carry the parcel's size receive the request.

## Driver verification

Documents are uploaded to `POST /api/driver/documents/{type}` (JPEG, PNG or PDF, 5 MB) and kept in the database, so
database backups include them. Only the driver and administrators can read them.

- Approval needs every required document type.
- A new upload or a vehicle change sends an approved driver back to review.
- Rejecting a required document of an approved driver asks them for information and takes them offline.
- An account cannot be suspended while its owner is driving a trip; suspending the driver stops new work at once.

## Administration

`/api/admin/*`: overview, drivers, documents, customers, requests, trips, finance, configuration, audit log.
Money is only ever added to: `settlements` (commission paid) and `adjustments` (corrections, note required).

## Ratings

`POST /api/{customer|driver}/trips/{id}/rating` with `stars` (1-5) and an optional `review`: once per side per completed
trip. Averages are shown with offers, requests and trips. An administrator can hide a rating, which removes it from the
average (`POST /api/admin/ratings/{id}/visibility`).

## Notifications

Saved in the database in the same step as the change that causes them (`GET /api/notifications`). The important ones are
also sent by a job through `PushProvider`, today the Telegram bot; users can turn that off in the app and an
administrator can turn it off for everyone (`notify_telegram_enabled`). An alert older than ten minutes is not sent.
Run one instance of the server, or messages are sent twice.

## Wallet

Ledger entries: cash collected, commission, settlement (driver paid the platform), payout (platform paid the driver, at
most what it owes), adjustment. Nothing is ever edited or deleted.

## Online payment

The customer picks the method with the request (`paymentMethod`: `cash`, `stripe`, `myfatoorah`); the trip keeps it. Only methods enabled for the country **and** with account keys are offered.

1. The trip completes. The driver is free at once; the customer cannot request again until it is paid (`unpaid` in `/api/customer/current`).
2. `POST /api/customer/trips/{id}/pay` returns the provider's page. One checkout per trip is open at a time.
3. The server asks the provider when the browser returns (`/api/payments/return/{reference}`), when a webhook arrives, and every 15 s for a day. Only a provider answer with our reference and amount counts.
4. The ledger gets `ONLINE_PAYMENT` (+fare) and `COMMISSION` (−), so online earnings pay off cash commission owed.

A driver who is handed cash instead calls `POST /api/driver/trips/{id}/cash-instead`. A payment that arrives after that is kept and flagged **must be refunded**.

Refunds (dashboard, Payments): partial or full, optionally taken from the driver with the matching commission returned. If the provider does not answer, the refund stays PENDING and counts against the amount until an administrator resolves it.

Webhooks (optional; polling covers development): `/api/payments/webhooks/stripe` (signature checked) and `/api/payments/webhooks/myfatoorah` (only prompts a status check). `BARQ_PUBLIC_URL` must be the server's address as a phone sees it.

## Cancellation, languages, address search

Settings in the dashboard: `customer_cancel_until` and `driver_cancel_until` (a trip state or `NONE`; never after the start), `languages`, `address_search_enabled`.

Address search uses a Nominatim server (`BARQ_GEOCODING_URL`). The public one is for development only: one request a second, no search-as-you-type.
