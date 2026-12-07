# Billing

Glosso is free for everyone, forever. There is no paid tier and no subscription: nothing is locked.
Anyone who wants to help keep the servers running can leave a voluntary tip, and a tip unlocks nothing.

## Tips (since 2.5.7)

How a tip is paid depends on the store, because Google Play's payments policy forbids sending users to
any other payment method from inside the app (an outside donation link is such a call to action):

- **Google Play build:** consumable in-app products through Play Billing (`PlayTipJar` in
  `androidApp/src/playstore`). The ids are `tip_small`, `tip_medium` and `tip_large`; create them in the
  Play Console as one-time products, active, with any prices (the app sorts them by price and shows the
  store's own price strings). Each paid tip is consumed on the device so it can be given again; there is
  no server-side verification because nothing is granted. With none of the products active, every
  support entry hides itself.
- **F-Droid and web:** the Ko-fi link (`KOFI_URL`). The F-Droid build carries no Google libraries.

Today asks once the learner has practised on three days, and an answer puts the card away (30 days for
"not now", 120 after a tip). You keeps a permanent row; About shows the Ko-fi link only where it is allowed.

## What 2.5.x removed

The app never sold anything: it always ran in an open beta in which the server unlocked every lesson, so
there were no paying users to migrate.

What was removed:

- the Google Play Billing client, the paywall and every Pro lock in the app;
- server-side purchase verification (`POST /v1/billing/verify`), the Real-time Developer Notifications
  webhook (`POST /v1/billing/rtdn`), and the plan, lifetime-grant and Beta Founder logic behind `/v1/me`;
- the related environment variables (`GLOSSO_PLAY_*`, `GLOSSO_BILLING_CACHE_TTL_SECONDS`, `GLOSSO_RTDN_*`,
  `GLOSSO_PRODUCT_MODE`, `GLOSSO_BETA_*`, `GLOSSO_PLANS_JSON`, `GLOSSO_LIMITS_JSON`, `GLOSSO_PRICING_JSON`).

The database was left alone. `glosso.entitlements`, `glosso.lifetime_grants` and the `beta_founder*`
columns of `glosso.users` (migrations V4 to V6) stay in place and are no longer written. The only code that
still touches them is the account move on Google sign-in, which carries those rows over to the account
instead of letting them be deleted with the placeholder user.

The current `/v1/config` and `/v1/me` shapes are in `docs/PRODUCT-CONFIG-CONTRACT.md`.
