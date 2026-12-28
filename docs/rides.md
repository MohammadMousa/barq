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
- **Feature flags** (`feature_*` settings, migration V7, edited with `PUT /api/admin/config/settings`, shown as `features` in
  `GET /api/public/config`): `bidding` (off: a driver can only offer the proposed price, otherwise `409 BIDDING_OFF`),
  `cash_payment`, `online_payment` (off: that kind is missing from `paymentMethods`), `scheduled_rides` and
  `multiple_stops` (both default off; the features arrive in the next steps). Code asks `FeatureFlags.enabled(...)`.
- **Scheduled rides** (V9, flag `scheduled_rides`): `POST /api/customer/requests` takes an optional `scheduledAt` (ISO
  instant, UTC). It must be at least `scheduled_min_lead_minutes` (30) and at most `scheduled_max_days` (7) ahead, else
  `400 SCHEDULE_OUT_OF_RANGE` (with `earliest`, `latest`); flag off gives `409 FEATURE_OFF`; more than
  `scheduled_max_pending` (3) waiting gives `409 TOO_MANY_BOOKINGS`. The answer is the same `{requestId}`. The request has
  status `SCHEDULED`, is invisible to drivers, and is listed in `GET /api/customer/current` as `scheduled` (newest
  fields as for `request`, plus `scheduledAt`). `scheduled_open_minutes` (15) before the time it becomes `OPEN`
  (same notifications and events as a new request; the customer gets `request.updated`) and the usual window runs. If the
  customer is busy it is retried each 5 s; still blocked after the time plus the request window, it becomes `EXPIRED`
  (`request.closed`). `POST /api/customer/requests/{id}/cancel` cancels a waiting booking. Open requests carry
  `scheduledAt` too, so the driver app can label them.
- **Multiple stops** (V10, flag `multiple_stops`, setting `max_stops` 1-5, default 3): rides only. `POST
  /api/customer/estimate` and `POST /api/customer/requests` take an optional `stops`: `[{lat, lng, address}]` in the
  order they are visited, between pickup and destination. The route, distance, time and fare use all points. Errors:
  `409 FEATURE_OFF` (flag off), `400 TOO_MANY_STOPS` (with `maxStops`), `400` for a parcel or a stop without coordinates.
  Requests (`request`, `scheduled`, the driver's `requests`) and trips (customer and driver) carry `stops`: `[{position,
  lat, lng, address, reachedAt}]`, empty without stops. During the trip the driver calls `POST
  /api/driver/trips/{id}/stops/{position}/reached` (only in progress, in order: `409 WRONG_STATE`, `409 STOP_ORDER`,
  `404` for an unknown stop; repeating is harmless) and gets the trip back; the customer gets `trip.updated`. Completing
  does not require every stop to be reached.
- **Public config extras**: `maxStops` and `scheduling` {`minLeadMinutes`, `maxDays`} in `GET /api/public/config`.
- **Dashboard**: `GET /api/admin/requests` and `GET /api/admin/trips` rows carry `stops` and (requests) `scheduledAt`;
  `GET /api/admin/requests/scheduled` lists waiting bookings (`id, service, proposedPrice, currency, pickup/dropoff
  lat and lng, distanceMetres, createdAt, scheduledAt, customerName, customerPhone, stops`), soonest first.
- **Policy pages** (V11, `pages` package): terms, privacy, faq, safety-tips, driver-rules, each in `ar` and `en`, as a whole
  HTML document with a draft and numbered published versions. Public: `GET /api/public/pages` →
  `{pages:[{page, lang, updatedAt, url}]}` (published only); `GET /api/public/pages/{page}?lang=en|ar` → the HTML (the other
  language when that one is not published, 404 when none), served with a sandbox Content-Security-Policy so nothing in it runs
  (no scripts, forms or plugins; links open in a new window). Admin (`/api/admin/pages`): list; `GET /{page}/{lang}` →
  `{draft, published, versions}`; `GET …/template` → starting text with the platform name and `support_contact` filled in
  (generic wording, to be checked for the country's law); `PUT …/draft {html}` (≤ 200 KB; `413 PAGE_TOO_LARGE`);
  `DELETE …/draft`; `POST …/publish` (`409 NO_DRAFT`); `GET …/versions/{id}`; `POST …/versions/{id}/restore` (into the draft).
  Settings `platform_name_en`, `platform_name_ar`, `support_contact`. Publishing and restoring are audited (`PAGE_PUBLISHED`,
  `PAGE_RESTORED`). Apps show links with `PageLinks` / `openPolicyPage` from `barq_shared` and open them in the browser.
- **Webhook protection** (V8, `integration/WebhookEvents`): the first delivery of an event records it and runs the work;
  a repeat is ignored; if the work fails the record is removed so the provider's retry is processed. Stripe: event `id`
  (signature already checked). MyFatoorah: hash of the body (it sends no event id and no signature we can check; the
  webhook only makes the server ask MyFatoorah, whose answer alone marks a payment paid).
- **Correlation id**: every answer has `X-Correlation-Id` (a caller's own plain 8-64 character id is kept); every log line
  carries it as `[cid]`.
- **`GET /api/admin/integrations/health`** (admin): `status` and one row per integration (`database`, each payment
  provider, `routing`, `address-search`, `telegram`) as `UP`, `DOWN` or `OFF` (not configured). Configuration only; no
  provider is called and no key is shown.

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

**Insights** (`GET /api/admin/insights?from&to`, dates `yyyy-MM-dd`, default the last 90 days): `peakHours` (`weekday` 1-7 Monday first, `hour`, `trips`, in the country's own time zone, `countries.timezone`), `paymentMethods` (`method`, `name` {en, ar}, `trips`, `amount`), `topDrivers` (10 by fares), `cancellationReasons` (`reason` code: who cancelled and how far the trip had got, such as `CUSTOMER_EN_ROUTE` or `DRIVER_ARRIVED`; `NO_DRIVER_FOUND` and `REQUEST_WITHDRAWN` for requests that never became a trip) and `commissionByWeek` (`weekStart` Monday in the country's time zone but never before `from`, `commission` from the ledger's commission entries net of reversals, so the weeks add up to the overview's `commissionRevenue` for the same range, and `gross`, the fares of trips completed that week). Daily trips and the cancellation rate are in the overview.

**Audit log** (`GET /api/admin/audit`, newest 300): every entry is an action code (`DRIVER_APPROVED`, `DOCUMENT_REJECTED`, `PAYOUT_RECORDED`, `COMMISSION_SETTLED`, `BALANCE_ADJUSTED`, `REFUND_REQUESTED`, `RATING_HIDDEN`, `SETTING_CHANGED` and so on) with `subjectType`, `subjectId`, the resolved `subject` name, `amount` and `currency`, and a `note` that a person typed. The dashboard words it in its language. Administrator sign-ins are recorded too (`ADMIN_LOGIN`); `barq.audit.sign-ins: false` leaves them out.

## Ratings

`POST /api/{customer|driver}/trips/{id}/rating` with `stars` (1-5) and an optional `review`: once per side per completed
trip. Averages are shown with offers, requests and trips. An administrator can hide a rating, which removes it from the
average (`POST /api/admin/ratings/{id}/visibility`). The trip still to rate is `toRate` in `/api/customer/current` and `/api/driver/current`:
`{tripId, name, service}`, where `service` is `RIDE` or `PARCEL` and `name` is the other side.

## Notifications

Saved in the database in the same step as the change that causes them (`GET /api/notifications`). The important ones are
also sent by a job through `PushProvider`, today the Telegram bot; users can turn that off in the app and an
administrator can turn it off for everyone (`notify_telegram_enabled`). An alert older than ten minutes is not sent.
Run one instance of the server, or messages are sent twice.
The customer's `DRIVER_ASSIGNED`, `TRIP_STARTED` and `TRIP_COMPLETED` carry `service` (`RIDE` or `PARCEL`) in `data`, so the app can word them for a parcel.

A notification is also sent to the user's open app at once, on the live-events socket: `{type: "notification.new", id, kind, data}` (`kind` is the notification type, `data` as in the list). The apps write the wording from `kind` and `data`. Document reviews send `DOCUMENT_APPROVED` and `DOCUMENT_REJECTED` (`documentType`).

## Driver earnings

`GET /api/driver/earnings?range=week|month`: `today`, `week` (last 7 days) and `month` (last 30) as `{trips, earnings}` (fare less commission of completed trips), `days` (the selected range, oldest first, one entry per server day with `trips`, `earnings`, `cash`, `online`), `cashTotal`, `onlineTotal` and `commissionOwed`.

## Wallet

Ledger entries: cash collected, commission, settlement (driver paid the platform), payout (platform paid the driver, at
most what it owes), adjustment. Nothing is ever edited or deleted.

## Online payment

The customer picks the method with the request (`paymentMethod`: `cash`, `stripe`, `myfatoorah`); the trip keeps it. Only methods enabled for the country **and** with account keys are offered (`paymentMethods` in `/api/public/config`, named as the gateway names them: "Card (Visa, Mastercard)", "mada / Apple Pay"). A paid payment keeps the `brand` the provider reports (`visa`, `MADA`, `Apple Pay`...), shown in the dashboard.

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

## Safety: trip sharing, SOS, document expiry

- `POST /api/customer/trips/{id}/share` → `{token, url}`. The customer's own running trip only; the same link is returned again. `url` is
  `<BARQ_PUBLIC_URL>/api/public/track/<token>`, a small page (English or Arabic by `Accept-Language`) that reads
  `GET /api/public/trips/{token}` every 10 s without signing in: `status`, `driverFirstName`, `vehicle`, `plate`,
  `pickupAddress`, `dropoffAddress`, `dropoffLat/Lng`, and the driver's `lat/lng/seenAt` only while the trip runs. No phone numbers,
  fares or customer name. The link works while the trip runs and for an hour after it ends (404 after).
- `POST /api/customer/trips/{id}/sos` and `POST /api/driver/trips/{id}/sos`, body `{lat, lng}` (both optional) → `{id}`. Only the
  person's own running trip (409 `WRONG_STATE` otherwise). One open alert per person per trip: pressing again returns the same id.
  The administrators are told by email (`barq.email.admin-to`) and by Telegram when `BARQ_TELEGRAM_ALERT_CHAT_ID` is set (a chat
  the bot can write to). Audit: `SOS_RAISED`, `SOS_RESOLVED`.
- Admin: `GET /api/admin/sos?onlyOpen=true` (newest first; names and phones of both people, plate, position, status) and
  `POST /api/admin/sos/{id}/resolve` with an optional `{note}`.
- Document expiry (V12): `document_types.has_expiry` (identity, licence, registration, insurance). An administrator gives
  `expiresOn` (`yyyy-mm-dd`, future) in `POST /api/admin/documents/{id}/review` when approving. `documents` lists in the driver and
  admin responses carry `expiresOn` and `hasExpiry`. Every morning (03:15, `barq.documents.expiry-cron`) `DocumentService.checkExpiry()`
  notifies the driver `document_expiry_warn_days` (setting, 14) ahead (`DOCUMENT_EXPIRING`: `documentType`, `documentName`, `date`, once),
  and rejects an expired one with the note `Expired` (`DOCUMENT_EXPIRED`; audit `DOCUMENT_EXPIRED`). If it was a required document the
  driver goes to `NEEDS_INFO` and gets no requests until a new one is approved. A new upload clears the date.
