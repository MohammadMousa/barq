# Flutter projects

All use `barq_shared` by path. Android only; `barq_admin` is web.

| Where | Files |
|---|---|
| `barq_shared/lib/src` | `api` (HTTP, `ApiException`), `app` (session, language, home frame), `sign_in`, `live` (state re-read on events and every 15 s), `realtime`, `map_view`, `location`, `ui` (errors, dialogs, `ActionButton`, names), `format`, `history`, `notifications`, `profile`, `rating`, `l10n` |
| `barq_customer/lib` | `home` (picks the screen from `/api/customer/current`), `new_ride`, `place_search`, `offers`, `trip`, `pay` |
| `barq_driver/lib` | `home`, `requests`, `trip`, `awaiting` (unpaid online trips), `wallet`, `documents`, `vehicle`, `location_reporter` |
| `barq_admin/lib` | `main` (shell and menu), `common` (loader, tables, forms), `pages/*` one per menu item (`ratings.dart` is a table used inside other pages) |

## Conventions

- A screen shows what the server says; after an action, refresh. No local state machine.
- Errors appear in a blocking dialog with OK (the dashboard's login uses an inline banner).
- An action with a serious cost gets `warnDanger` (red, must confirm).
- Strings: `barq_shared/lib/src/l10n/app_en.arb` and `app_ar.arb`, then `flutter gen-l10n`. The dashboard writes
  both languages inline with `tr(context, en, ar)`.
- Numbers with thousands separators (`money`, `count`); accept Arabic digits (`westernDigits`).
- Never store a password on the device.
- Format with `dart format -l 120`.
