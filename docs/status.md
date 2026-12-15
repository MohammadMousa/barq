# Status

Last updated: 2026-12-15. Update this file at the end of each piece of work.

## Done (spec version 1.7)

| Step | Content |
|---|---|
| 1 | Project setup, Telegram-code sign-in, admin login, configuration tables |
| 2 | Cash ride: request, offers, trip with start code, cash confirmation, commission debt, live events |
| 3 | Parcels, driver documents and review, admin dashboard |
| 4 | Ratings, notifications (in-app + Telegram), driver-approaching, payouts |
| 5 | Online payment (Stripe, MyFatoorah), refunds, cancellation/language settings, address search |

## Checked

- Backend tests (including payments against fake providers) and `barq_shared` tests pass; all apps analyze clean.
- Real test-mode checkout, payment, return and partial refund with both Stripe and MyFatoorah.
- Address search against the public Nominatim server.
- On a real phone (steps 1–3): driver sign-in, vehicle, documents screen, parcel trip end to end.
- Dashboard in a browser (steps 3): review, trips, finance, settings, recording a payment, Arabic layout.

## Not checked yet

- On a phone: step 4 and 5 screens (ratings, notifications, pay screen, "I was paid in cash", address search),
  the red warning before changing documents, picking a photo or camera for a document.
- In the dashboard: the Payments page, hiding a rating, the new settings, viewing a PDF document.
- A real Telegram notification.

## Screenshot polish (2026-12-15)

Done in `barq_shared` / `barq_customer` after reviewing on a real phone against a seeded backend:

- Branded sign-in (wordmark, tagline), profile screen, drawer header (avatar, name, phone).
- Offers: "3 offers" title with Arabic plural forms, draggable sheet over a larger map.
- History rows: status chip, two-line From/To with markers, payment and Parcel chips, no payment reference.
- Notifications: type icons and relative time. Rating dialog stars fit small screens.
- Map tiles cached on disk for 30 days, retried on lookup failure; the "No connection" banner needs two failed reads.
- Optional `BARQ_FAKE_LOCATION` build flag (point or route): the real GPS is not read when it is set.
- Tests: `barq_customer/test/layout_test.dart` (360x800, en/ar, text x1.3), `barq_shared/test/location_test.dart`.

## Dashboard polish (2026-12-15)

- Overview: KPI tiles (requests, acceptance and cancellation rate, average fare) and per-day charts of completed trips and
  gross volume (`daily` in `GET /api/admin/overview`, last 30 days unless dates are given).
- Arabic: amounts and dates are kept left to right; wordmark "برق"; audit log shows translated actions and names
  (`subject`, `stars`, `rater`, `ratee` in `GET /api/admin/audit`, newest first).
- Settings grouped and shown in readable units; branded sign-in; Payments shows the tail of the provider reference.
- Admin lists are capped at 1000 rows (was 200).
- Not looked at in the browser: the "Total" chart label, Arabic Settings after grouping.


## Not done

- Nothing is committed in any of the five repositories.
- Deployment: needs a server, a domain and HTTPS (release builds refuse plain HTTP); production payment keys and
  webhooks; `BARQ_PUBLIC_URL`, `BARQ_CORS_ORIGINS`, the dashboard's `web/config.json`.
- Before launch: own tile, routing (OSRM) and geocoding (Nominatim) servers; real fares, debt limits, countries;
  an upgrade of Spring Boot (3.2.5 is out of support; left alone on purpose, it can break things).
- Later: FCM push (needs the user's Firebase project), iOS, mixed cash/online payment (out of version 1).

## Known limits

- Address search covers the whole country; nearby results do not come first.
- MyFatoorah uses payment method id 2 (card), which depends on the merchant account.
- Currencies with three decimals have not been tried with Stripe.
- The online payment status is polled for one day; later it needs a webhook or the customer's return.
