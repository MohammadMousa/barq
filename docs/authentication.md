# Sign-in

Customers and drivers sign in with their phone number and a Telegram code. They have no password.
Administrators sign in with a username and password.

Protected calls send `Authorization: Bearer <token>`. A token stays valid until logout, suspension or removal by
the session cap. It acts in one role only: `CUSTOMER`, `DRIVER` or `ADMIN`.

## Setting up Telegram

1. In Telegram, open **@BotFather**, send `/newbot` and follow it.
2. Put the token in `.env` as `BARQ_TELEGRAM_BOT_TOKEN`, then run `docker compose up -d barq`.

The server fetches the bot's messages (long polling), so it needs no public address. Only one running server may
use a bot.

## Phone sign-in

| Call | Body | Answer |
|---|---|---|
| `POST /api/auth/telegram/start` | `{app: "CUSTOMER"\|"DRIVER", language?: "en"\|"ar", phone?}` | `{requestId, botLink, expiresInSeconds, codeSent}` |
| `POST /api/auth/telegram/verify` | `{requestId, code, appVersion?}` | the sign-in answer |

1. The app calls `start`, keeps `requestId` and opens `botLink`.
2. The person taps Start, then **Share my phone number**. Only their own contact is accepted.
3. The bot sends a 6-digit code, which they type into the app. The app calls `verify`.

A number that has used the bot before gets its code immediately when `start` receives `phone`
(`codeSent: true`). The first sign-in creates the account; the same number can be both customer and driver.

A request lives 10 minutes and a code 5 minutes, with 5 attempts. Limits: 10 starts per address in 10 minutes,
5 codes per phone per hour, 300 starts per hour in total. Waiting requests are in memory, so a restart ends them.

## Calls

| Call | Who | Notes |
|---|---|---|
| `POST /api/auth/login` | admin | `{username, password, appVersion?}`; 5 tries per username in 15 minutes |
| `POST /api/auth/logout` | any | ends this session |
| `GET /api/me` | any | |
| `PUT /api/me` | any | `{fullName?, language?}` |
| `GET /api/public/config` | no session | active country, currency, payment methods, whether phone sign-in is on |

The sign-in answer is `{token, user: {id, role, phone, username, fullName, language}, newAccount}`.

## Errors

`{error, message}`, sometimes with `attemptsLeft` or `retryAfterSeconds`.

| `error` | HTTP |
|---|---|
| `INVALID_REQUEST`, `PHONE_INVALID` | 400 |
| `UNAUTHORIZED`, `INVALID_CREDENTIALS`, `CODE_WRONG` | 401 |
| `FORBIDDEN`, `ACCOUNT_SUSPENDED`, `ACCOUNT_NOT_ALLOWED` | 403 |
| `TELEGRAM_OFF`, `REQUEST_NOT_FOUND` | 404 |
| `CODE_NOT_SENT` | 409 |
| `CODE_EXPIRED` | 410 |
| `TOO_MANY_REQUESTS`, `TOO_MANY_ATTEMPTS` | 429 |
| `TELEGRAM_UNAVAILABLE` | 503 |
