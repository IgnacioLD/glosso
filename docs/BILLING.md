# Billing

The course is free for everyone, forever, and complete: every lesson, every level, the pronunciation
feedback and the conversation tutor at its free daily allowance. Nothing of that is locked or will be.

Supporting the project is how the servers and the models get paid, and from the tutor on it gives something
back: **a patron gets more tutor time each day, with better models** (`docs/TUTOR-CHAT-CONTRACT.md`,
"Patrons"). That is the only thing money changes. A patron gets no extra lessons, no extra levels and no
different scores, and a learner who never pays misses none of the course.

This replaces the earlier rule that a tip unlocks nothing. The patron mode is off on the server until the
owner turns it on (`GLOSSO_TUTOR_PATRON=1`); until then this document describes what is built, not what is live.

## Two things a learner can pay for

| | What it is | What it gives | Where |
|---|---|---|---|
| A tip | A one-time thank you (`tip_small`, `tip_medium`, `tip_large`) | Nothing: it is a gift | Play build, through Play Billing. On F-Droid and the web the Ko-fi link |
| A patron pass | A one-time purchase for a period (`patron_month` 30 days, `patron_year` 365 days) that never renews | The patron tutor allowance until the pass ends | Play build, through Play Billing. On F-Droid and the web, a patron code from the owner |

Because a pass gives access to something in the app, it is a purchase and not a donation, and each store's
rules for purchases apply to it.

## Google Play

Read on 2026-12-20: the Payments policy (support.google.com/googleplay/android-developer/answer/9858738),
its FAQ (answer/10281818), the Families policy (answer/9893335), and the Play Billing documentation
(developer.android.com/google/play/billing: `integrate`, `security`, `one-time-products`, `deprecation-faq`).

- **Play Billing only.** Apps "must use Google Play's billing system" for in-app features. So in the Play build
  the pass is sold through Play Billing and nowhere else.
- **No pointing elsewhere.** The app "may not lead users to a payment method other than Google Play's billing
  system", and that covers "webviews, buttons, links, messaging, advertisements, or other calls to action".
  The Play build therefore shows no Ko-fi link (already so since 2.5.7), no field for a patron code and no
  sentence about passes being available anywhere else.
- **The tip exemption does not cover a pass.** A contribution needs no Play Billing only when it "does not
  grant access to any digital content or services". A tip stays a gift; a pass does not qualify.
- **Library version.** The app uses Play Billing Library 9 (`play-billing` in `gradle/libs.versions.toml`),
  which Google accepts for new apps and updates until 31 August 2028.
- **Three days.** A purchase that is not acknowledged or consumed within three days is refunded by Google. A
  pass is consumed by the app only after the server has confirmed it.
- **Verified on the server.** Google's guidance is to send the purchase token to a backend, check it with the
  Play Developer API (`purchases.products.get`) and only then grant anything. The server does exactly that.
- **Families.** The policy forbids "shocking or emotionally manipulative tactics to encourage ... in-app
  purchases" and reserves the right to act on "overly aggressive commercial tactics", and it asks developers to
  tell users when an app starts using in-app purchases. The pass is offered once, calmly, where the tutor's
  daily allowance is shown, and never interrupts a lesson. See the owner's list below for the declarations.

### Why a one-time pass and not a subscription

- A pass that ends by itself can never surprise a family with a charge nobody remembers, in an app that
  children use. A subscription renews until someone cancels it.
- It needs far less machinery: no renewals, grace periods, account holds, pauses or price-change consents, and
  no Real-time Developer Notifications to follow them. One API call verifies a pass.
- It matches what is being sold: the owner pays for model use as it happens, and a pass buys a period of it.
- The cost is that a patron has to buy again when the pass ends, so recurring support will be lower than with
  a subscription. If that matters later, a subscription can be added beside the passes; the server's patron
  pool does not change.

Suggested prices (2026-12-21, after the owner chose the $15-a-million voices): about 4.99 EUR for the month and
39.99 EUR for the year. A pass gives 60 turns a day and its own cloud voice allowance
(`GLOSSO_TUTOR_VOICE_USD_PER_PASS`, $0.10 a day). A patron who uses every turn and all the voice every day
costs about $3.50 a month, under what a month's pass leaves after Google's fee. All passes together stop at
`GLOSSO_TUTOR_PATRON_USD_PER_DAY` for text and `GLOSSO_TUTOR_VOICE_PASS_USD_PER_DAY` for voice: raise both as
passes sell. Google's service fee was not re-read for this document; check it in the Play Console.

In the app the pass is shown as the Pro tier of the tutor; the app keeps its name. The `fdroid` flavor has no
pass: there the tutor runs on downloaded models or on the learner's own OpenRouter key.

### How a pass travels

1. The app lists the passes with Play's own price strings (`PatronPass.passes`) and opens Play's payment sheet.
2. Play answers a purchase token. The app sends it to `POST /v1/tutor/patron/play`.
3. The server asks Google about the token. A paid purchase becomes a patron code that ends when the pass
   does; a pending, cancelled, refunded or unknown one gives nothing.
4. The app stores the code, sends it with every tutor request, and tells Play the pass was delivered
   (`PatronPass.finish`, a consume), so it can be bought again later.
5. If the server could not be reached, the purchase stays open; the app redeems it at the next start
   (`PatronPass.unfinished`). Redeeming twice gives the same code.

The server stores nothing about a purchase: no token, no order, no link to a person. The code proves itself.

What that simplicity costs, said plainly:

- **A pass lives on the phone that bought it.** A consumed purchase is not listed again by Play, so a new
  phone cannot fetch the code. Moving it would need the server to keep patron status against the account that
  Sign in with Google already moves; the tables for that exist (`glosso.entitlements`, V4) and are unused.
- **A refund is not taken back automatically.** A refunded purchase can no longer be redeemed, but a code
  already issued works until its last day unless the owner revokes it by id (`GLOSSO_TUTOR_PATRON_REVOKED`).
  Google's Voided Purchases API would automate that. What a refunded pass can cost is bounded by the patron
  spend ceiling.

### Code

- App: `PatronPass` (`shared/.../PatronPass.kt`) is the seam; `PlayPatronPass`
  (`androidApp/src/playstore`) implements it with Play Billing and `Flavor.install()` sets it. The F-Droid
  flavor leaves `patronPass` null and contains no billing class (`FdroidFlavorTest`). No screen uses it yet.
- `PlayTipJar` consumes only its own tip products, so it can never swallow a pass.
- Server: `PlayPurchases.kt` (`GooglePlayVerifier`), `TutorChat.redeemPlay`, `PatronCodes`.

### Server configuration

| Variable | Meaning |
|---|---|
| `GLOSSO_TUTOR_PATRON` | `1` turns the patron mode on. Off by default: no code is accepted and nothing can be spent |
| `GLOSSO_TUTOR_PATRON_SECRET` | At least 32 bytes; signs the patron codes |
| `GLOSSO_TUTOR_PATRON_PRODUCTS` | Play products that are passes and their days. Default `patron_month=30,patron_year=365` |
| `GLOSSO_PLAY_PACKAGE` | The app's package name, `me.shirobyte42.glosso` |
| `GLOSSO_PLAY_VERIFY_SERVICE_ACCOUNT_JSON` | The content of a Google service account file that may read purchases |

Use a **separate** service account for this, not the one that uploads releases (`PLAY_SERVICE_ACCOUNT_JSON`):
that one can publish the app and must not sit on a public server. The new one needs only the Play Console
permissions "View financial data, orders, and cancellation survey responses" and "Manage orders and
subscriptions".

## F-Droid and the web

Neither has a store that sells anything, and the F-Droid build may not contain Google's billing library. A
patron there supports the project on Ko-fi and receives a patron code from the owner
(`POST /v1/admin/tutor/patron-codes`), which the app takes in a code field. Those builds may say so and link to
Ko-fi. Keep that wording out of anything the Play build shows, including shared strings.

## What only the owner can do

In the Play Console:

- Create the one-time products `patron_month` and `patron_year` (consumable, active) and set their prices
  per country. The tax and payments profile already exists for the tips.
- Create the separate service account in Google Cloud, enable the Google Play Developer API, invite its
  address under Users and permissions with the two permissions above, and give the JSON to the server.
- Add licence testers so purchases can be tried without paying.
- Review the declarations that change:
  - **In-app purchases:** already declared for the tips; the listing must now say that a purchase gives
    something.
  - **Data safety:** the tutor sends conversation text, and with the cloud voice the learner's recorded
    turns, to a processor. `docs/PLAY-DATA-SAFETY.md` must be answered again before the tutor ships.
  - **Target audience and content:** an app that children may use, with purchases and a chat with a model.
    Check the Families requirements again with the final screens; a neutral age screen is required only if
    non-approved SDKs or ads are used, and the app has neither.
  - **Ads:** still none.
- Decide the prices, and whether the tips stay beside the passes.

Elsewhere:

- The store listings (`docs/store/play-listing`, `fastlane/metadata`) and the privacy policy
  (`docs/PRIVACY.md` and its translations) still say there is no paid tier. They are published to users, so
  they were left as they are until the tutor and the passes are live; change them in the release that ships
  them. Proposed listing sentence: "Glosso is free, with no ads. The whole course is free. Supporters get more
  daily time with the conversation tutor."

## What 2.5.x removed

The app never sold anything before: it always ran in an open beta in which the server unlocked every lesson,
so there were no paying users to migrate.

What was removed then, and stays removed:

- the paywall and every Pro lock in the app;
- server-side verification of subscriptions (`POST /v1/billing/verify`), the Real-time Developer
  Notifications webhook (`POST /v1/billing/rtdn`), and the plan, lifetime-grant and Beta Founder logic behind
  `/v1/me`;
- the related environment variables (`GLOSSO_PLAY_*` of that time, `GLOSSO_BILLING_CACHE_TTL_SECONDS`,
  `GLOSSO_RTDN_*`, `GLOSSO_PRODUCT_MODE`, `GLOSSO_BETA_*`, `GLOSSO_PLANS_JSON`, `GLOSSO_LIMITS_JSON`,
  `GLOSSO_PRICING_JSON`).

The database was left alone. `glosso.entitlements`, `glosso.lifetime_grants` and the `beta_founder*`
columns of `glosso.users` (migrations V4 to V6) stay in place and are not written. The only code that
still touches them is the account move on Google sign-in, which carries those rows over to the account
instead of letting them be deleted with the placeholder user.

The current `/v1/config` and `/v1/me` shapes are in `docs/PRODUCT-CONFIG-CONTRACT.md`.
