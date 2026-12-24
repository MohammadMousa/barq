# Flutter projects

All use `barq_shared` by path. Android only; `barq_admin` is web.

| Where | Files |
|---|---|
| `barq_shared/lib/src` | `api` (HTTP, `ApiException`), `app` (session, language, home frame), `sign_in`, `live` (state re-read on events and every 15 s), `realtime`, `map_view` (cached tiles, dark tiles, pulse while searching), `location`, `theme` (`barqTheme`, `tone`), `toast` (message sliding in from the top), `pulse`, `ui` (errors, dialogs, `ActionButton`, payment icons and names), `format`, `history`, `notifications`, `profile`, `rating`, `l10n` |
| `barq_customer/lib` | `home` (picks the screen from `/api/customer/current`), `new_ride`, `place_search`, `offers`, `trip`, `pay`, `payment_sheet` |
| `barq_driver/lib` | `home`, `requests` (offline/online home with the "today" card; request cards with timer bar, stops and quick offers), `trip` (payment panel: method and cash to collect), `awaiting` (unpaid online trips), `wallet` and `earnings` (7/30-day totals, daily bars split cash/online, commission owed), `documents`, `vehicle`, `location_reporter`, `text` (driver-only wording in both languages) |
| `barq_admin/lib` | `main` (shell and menu), `common` (loader, tables, forms), `pages/*` one per menu item (`insights.dart` for business charts), `theme: appTheme in common` (`ratings.dart` is a table used inside other pages) |

## Look and settings

- One theme per app, in `barq_shared` (`package:barq_shared/theme.dart`, which needs only Flutter's own widgets):
  `barqTheme(BarqKind.client | driver | portal, brightness)`. The customer app is "daylight" (indigo, soft 28 px
  sheets, pill buttons, light first), the driver app "night road" (navy and amber, 18 px corners, 58 px touch targets,
  dark first) and the dashboard "control room" (petrol, 8 px corners, hairlines, no shadows). Colours are a `ColorScheme`
  plus the `BarqTokens` extension (`context.tokens`: `bg`, `muted`, `line`, `soft`, `spark`, `go`, `ok`, `warn`,
  `danger`, `parcel`, `star`, `map`, `road`, radius and touch sizes). Widgets use tokens and never write a colour of
  their own. Spark yellow (`tokens.spark`) means only "live, happening now": the searching pulse, offers arriving,
  the driver's position, the notification toast. The driver's marker is a taxi on a ride and a parcel on a parcel
  trip (`MapView.parcel`); the offers sheet takes its top radius from the tokens and the waiting icon follows the
  service. The price figure on the new-request sheet is 44 px. A test keeps every text pairing at WCAG AA.
- The mark is `BarqBolt` (and `BarqWordmark`); a route with no path from the server is drawn as a zigzag (`zigzag`).
- Fonts are bundled in `barq_shared` (`assets/fonts`, SIL Open Font License, licences beside them): Readex Pro for
  titles and numbers, IBM Plex Sans Arabic for text. Apps declare nothing; `BarqApp` builds the light and dark themes.
  Animations (pulse, toast) stand still when the phone has animations turned off.
- Dark mode follows the phone by default. The drawer's "Appearance" entry (added by `HomeScaffold`) lets the person
  choose system, light or dark; it is kept on the phone (`Session.themeMode`). Map tiles are inverted when dark. The driver app starts dark
  until the driver chooses.
- `HomeScaffold` shows a toast with the newest notification when the unread count rises while the screen is open;
  tapping it opens the notification list. Wording comes from `notificationText`, in the app's language.
- Payment methods: `paymentIcon`, `paymentName` and `PaymentLabel`. Names come from the server's public configuration
  when it lists them.
- `BARQ_FAKE_LOCATION=lat,lng` (a build option, `--dart-define`) replaces the phone's position everywhere; several
  points separated by `;` make a route that the driver app walks. Leave it out for normal builds.

## Online payment in the app

"Pay now" on the pay screen asks the server for the payment page (`POST /api/customer/trips/{id}/pay` returns
`{url, reference}`) and opens it in a sheet inside the app (`barq_customer/lib/payment_sheet.dart`, a web view under the
app's own title bar, theme and text direction). The sheet closes by itself when the page reaches the server's return
address, `<api>/api/payments/return/<reference>`, or by hand with the close button. Either way the sheet marks nothing
as paid: the pay screen then asks the server again for a few seconds, and the paid state appears (and a short message)
only when the server says the provider confirmed. Links to other apps (a bank or wallet) open outside the sheet. On
platforms without a web view the page opens in the browser, as before.

## Conventions

- A screen shows what the server says; after an action, refresh. No local state machine.
- Errors appear in a blocking dialog with OK (the dashboard's login uses an inline banner).
- An action with a serious cost gets `warnDanger` (red, must confirm).
- Strings: `barq_shared/lib/src/l10n/app_en.arb` and `app_ar.arb`, then `flutter gen-l10n`. The dashboard writes
  both languages inline with `tr(context, en, ar)`.
- Numbers with thousands separators (`money`, `count`); accept Arabic digits (`westernDigits`).
- Never store a password on the device.
- Format with `dart format -l 120`.
