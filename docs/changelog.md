# Changelog

## Unreleased — Version 2, Phase 2 (spec 1.8)

Feature flags (bidding, cash, online payment, scheduled rides, multiple stops); scheduled rides (V9) and multiple stops
(V10); webhook once-only protection (V8), correlation ids, integrations health page; shared timeouts, retries and error
categories for outside calls; one-time codes separated from delivery (`OtpCodes`, `OtpChannel`); email (SMTP, English and
Arabic templates); a maps interface over the OpenStreetMap adapter; policy pages (terms, privacy, FAQ, safety tips, driver rules) edited in the dashboard and read in the apps (V11). Trip sharing link, SOS alerts and document expiry dates (V12); MyFatoorah webhook signature, nightly reconciliation of late online payments, Telegram calls through the shared wrapper. See [integrations.md](integrations.md).

## 2026-12-16 — initial public commit

First commit of all five repositories (backend, shared package, customer app, driver app, dashboard): sign-in,
cash and online payment rides, parcels, driver documents and review, ratings, notifications, finance, English and
Arabic. Test-mode payments only; not deployed.
