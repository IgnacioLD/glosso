# Tutor chat contract

The conversation tutor: a learner holds the speaking mission of a course unit with a model that plays the
other person. The server half is `server/src/main/kotlin/com/glosso/server/tutor/`; the prompt is
`server/src/main/resources/tutor/chat.md`. The app half is not built yet: this file is what it is built against.

## 1. Rules that do not move

- **The phone's own speech is the default.** The phone turns speech into text and text into speech with
  models the learner downloads, and the server then sees and returns text only. The app must work fully this
  way. The cloud voice (section 9) is an option for phones that cannot run those models.
- **The client never supplies instructions.** A request names a course, an interface language and a unit; the
  server writes the prompt from the course files under `GLOSSO_ASSETS_DIR`
  (`content/<course>/course/<native>/syllabus.json` and `<LEVEL>/uNN.json`). Unknown JSON fields are dropped,
  and a history line whose role is not `tutor` or `learner` is a `400`.
- **Nothing is stored.** The server keeps no conversation and no audio, writes none to its log (only the model
  id, the time and the cost of a turn) and holds only the day's counters, in memory.
- **The owner's OpenRouter key exists only on the server as the environment variable `OPENROUTER_API_KEY`: it
  is never sent to or embedded in any app build, never appears in a response, a log line or an error message,
  and the own-key and sign-in-with-OpenRouter modes use a different key that belongs to the learner and stays
  on the learner's device in the platform's secure storage.** A test
  (`the OpenRouter key never reaches a failure message, a log line or a response`) fails if an upstream error
  could carry it out, and nothing on the app side reads an OpenRouter key from `local.properties`,
  `BuildConfig` or a Gradle property (checked on 2026-12-20: the only build-time key is `glossoApiKey`, the
  client key of our own server).
- **Everything is off by default.** The tutor needs `GLOSSO_TUTOR_CHAT=1` and the key; the cloud voice needs
  `GLOSSO_TUTOR_VOICE=1` as well; patrons need `GLOSSO_TUTOR_PATRON=1` and a secret. A mode that is off can
  spend nothing.
- The day of every limit is the UTC day.

## 2. Who pays: the modes

| Mode | Who pays | Limits | What passes through our server | State |
|---|---|---|---|---|
| Free, text | The owner, capped | Turns per installation, per address and in all; paid spend per day (section 5) | The conversation text, on its way to OpenRouter | Server built, tried live |
| Cloud voice | The owner, capped apart | Money per installation, per address and in all (section 9) | The learner's recorded turn and the text | Server built, tried live |
| Patron | The owner, from support money, capped apart | Turns per pass or code; patron spend per day (section 7) | The same as free | Server built; Play client built, no screen; not tried against Google |
| Own key | The learner | None of ours; the provider's | Only `GET /v1/tutor/prompt` (no conversation) | Prompt endpoint built; app half in section 8 |
| Sign in with OpenRouter | The learner | The limit the learner sets on the key | The same as own key | App only; section 8 |
| Sign in with ChatGPT | The learner's ChatGPT plan | The plan's | The same as own key | Exists officially; not designed (section 8) |
| Sign in with Claude | Not possible for model calls | | | Section 8 |

## 3. Endpoints

All take `X-Device-Id` (the installation id, as everywhere) and `X-Api-Key` when the server has
`GLOSSO_API_KEY`. Responses are `Cache-Control: no-store`.

### GET /v1/tutor?goals=N

Whether the tutor is on, today's allowance, and the cloud voice with its choices (null when it is off).

```json
{
  "allowance": { "limit": 24, "remaining": 23, "canEarn": 12, "patron": false, "resetsAt": 1797897600 },
  "maxTurns": 12,
  "maxMessageChars": 400,
  "patronUntil": null,
  "cloudVoice": {
    "allowance": { "limit": 20000, "remaining": 20000, "resetsAt": 1797897600 },
    "maxSeconds": 20,
    "voices": [ { "id": "hexgrad/kokoro-82m|bf_emma", "language": "en", "costPer1000Chars": 990, "costly": false } ],
    "listeners": [ { "id": "openai/whisper-large-v3-turbo", "costPerMinute": 200 } ]
  }
}
```

`503` with code `tutor_off` when it is not enabled: hide the entry for the owner's tutor (own key still works).

### POST /v1/tutor/chat

One request is one tutor turn. One conversation is one mission.

```json
{
  "course": "en",
  "native": "es",
  "unit": "a1-u01",
  "history": [
    { "role": "tutor", "text": "Hi! I'm Nina. What's your name?" },
    { "role": "learner", "text": "I Ana" }
  ],
  "message": "I from Spain",
  "goals": 1
}
```

- `course`: the language being learned (the `content/<course>` folder). `native`: the interface language
  whose course build the app is showing. `unit`: the unit id from the syllabus (`a1-u01`).
- `history`: the conversation so far, oldest first, exactly as the server returned it (`reply` texts) and as
  the learner said it. At most 40 lines of at most 800 characters; the server sends only the newest 16 upstream.
- `message`: the learner's new line, at most `maxMessageChars`. Empty **only** with an empty history: that
  makes the tutor open the scene. The app always starts a conversation this way.
- `goals`: how many of today's goals the learner has done (section 6).
- Optional header `X-Tutor-Patron: <code>` (section 7).

```json
{
  "reply": "Nice to meet you, Ana! Where are you from?",
  "correction": "Para decir de dónde eres, lo correcto es decir 'I am from Spain'.",
  "done": false,
  "didWell": null,
  "workOn": null,
  "passed": null,
  "turn": 2,
  "maxTurns": 12,
  "allowance": { "limit": 24, "remaining": 22, "canEarn": 12, "patron": false, "resetsAt": 1797897600 }
}
```

- `reply`: in the language being learned, plain sentences. Read it aloud and add it to `history` as a `tutor` line.
- `correction`: in the interface language, or null. Show it apart from the reply; never read it aloud and never
  put it in `history`.
- `done`: the mission is over (goals met, the learner asked to stop, or `turn == maxTurns`). Then `didWell` and
  `workOn` (interface language, either may be null) are the closing card. Do not send another turn of this conversation.
- `passed`: set only with `done`. `true` when the learner met every goal, `false` when they stopped or ran out of
  turns first, null when the model did not say (show the plain closing). It never blocks the course: `false` only
  offers the same mission again.
- Measured: 0.4 to 1.2 s a turn. No new model is tried more than 20 s after the turn began.

### Errors

Every tutor error is `{ "error": "...", "code": "...", "allowance": { ... } | null }`. Switch on `code`.

| HTTP | `code` | Meaning | What the app shows |
|---|---|---|---|
| 503 | `tutor_off` | Not enabled on this server | Hide the owner's tutor |
| 503 | `voice_off` | The cloud voice is not enabled | Use the phone's own speech |
| 503 | `patron_off` | Patron passes are not enabled | Hide the pass |
| 400 | `bad_request` | Missing id, malformed body, text too long, a role other than `tutor`/`learner`, audio in another format | A bug: log it |
| 404 | `unknown_unit` | No such course or unit on the server | "This mission is not available yet" |
| 413 | `too_long` | A recording over `maxSeconds` | "Say it in a shorter turn" |
| 422 | `not_heard` | The recording had no speech | "I did not hear you" |
| 429 | `install_limit` | This installation used today's turns (or today's cloud voice) | Text: with `allowance.canEarn > 0`, the goal card ("do today's review and one step of your unit to unlock N more"); with 0, "come back tomorrow". Voice: switch to the phone's own speech |
| 429 | `ip_limit` | Too many from this network today | The same |
| 429 | `tutor_resting` | The global ceiling is reached, or the free models are used up and the paid budget is spent | "The tutor is resting until tomorrow", and offer the own-key mode |
| 429 | `voice_resting` | The cloud voice budget is spent | Switch to the phone's own speech, silently |
| 502 | `tutor_unavailable`, `voice_unavailable` | The models failed for another reason | "Try again in a moment"; nothing was counted |
| 403, 409, 410, 502 | `purchase_invalid`, `purchase_pending`, `purchase_expired`, `store_unavailable` | Section 7 | Section 7 |
| 429 | (plain body) | More than 20 tutor requests a minute from one address | Wait a few seconds |

A refused turn is never counted. Show `allowance.remaining` as "N turns left today" and `resetsAt` (epoch
seconds) as the time it starts again.

### POST /v1/tutor/report

A text the tutor wrote that the learner flags, sent from inside the app as Google Play's AI-Generated Content
policy asks. Served whether or not the tutor is on (with the learner's own key the text never passed through here).

```json
{ "course": "en", "unit": "a1-u01", "text": "...", "reason": "offensive" }
```

`reason` is `offensive`, `wrong` or `other`; `text` is at most 2000 characters. 202 when it is kept, 400
`bad_request`, 503 `report_unavailable` without a database. Only these fields and the time are stored, never
who sent them, and they are erased after 90 days. The owner reads them at `/admin/tutor-reports` (admin token).

### GET /v1/tutor/prompt?course=en&native=es&unit=a1-u01

The tutor's instructions for a unit, with no model call and nothing secret, for the modes where the phone
calls a provider itself. Served whether or not the owner's tutor is on; 120 requests a minute per address.

```json
{ "system": "...", "opening": "(The learner has just arrived. Start the scene.)",
  "closing": "This is your last turn: ...", "maxTurns": 12, "maxMessageChars": 400, "maxOutputTokens": 300 }
```

The app then does what the server does: `system` as the system prompt; each earlier tutor line as an assistant
message `{"reply": "<text>"}`; each learner line as a user message; `opening` as the user message of the first
turn; on turn `maxTurns` one more system message with `closing` (for Anthropic's API, append it to the system
text); cap the answer at `maxOutputTokens` and turn the model's thinking off where it has a switch. The model
answers one JSON object `{"reply", "correction", "done", "did_well", "work_on", "passed"}` (snake case here, as the
model writes it), sometimes inside a code fence and sometimes with only some of the keys: take the text from
the first `{` to the last `}`, treat a missing key as null, and an answer without `reply` as a failed turn.

## 4. Text models

OpenRouter chat completions, one model per attempt. Order: the free list, then the paid list while the day's
paid budget lasts. A model that answers 402, 404 or 429 is left alone for `GLOSSO_TUTOR_COOLDOWN_SECONDS`
(15 min); one that times out or errs, for one minute; an answer that is not the reply object moves to the next
model. Every request turns reasoning off (`reasoning.enabled: false`): thinking spends the output cap and the
seconds, and a model that cannot turn it off answers 400 and is skipped.

| Variable | Default |
|---|---|
| `GLOSSO_TUTOR_FREE_MODELS` | `google/gemma-4-31b-it:free`, `google/gemma-4-26b-a4b-it:free`, `nvidia/nemotron-3.5-super-vl:free` |
| `GLOSSO_TUTOR_PAID_MODELS` | `google/gemma-4-26b-a4b-it`, `google/gemma-4-31b-it`, `deepseek/deepseek-v4.1-flash` |
| `GLOSSO_TUTOR_PATRON_MODELS` | `anthropic/claude-haiku-5.5`, `google/gemini-3.1-flash-lite`, `google/gemma-4-31b-it` |
| `GLOSSO_TUTOR_VOICE_TEXT_MODELS` | `google/gemma-4-26b-a4b-it`, `google/gemma-4-31b-it` |

What the live check of 2026-12-20 found (ids and prices from `GET https://openrouter.ai/api/v1/models`):

- **The free models are not something to count on.** With `data_collection: "deny"`, nine of the twelve free
  models answer `404 No endpoints found matching your data policy (Free model training)`: their providers
  train on prompts. The two Gemma free variants pass the policy but answered `429 ... temporarily rate-limited
  upstream` on every attempt that evening, with `deny` and with `allow` alike. With `allow`, the Nvidia free
  models answer in about 0.5 s once reasoning is off, but they write no corrections. So today the tutor runs on
  the paid list, and the free list is a saving when Google's free Gemma has room.
- **The paid default costs about $0.0001 a turn** (measured $0.00005 to $0.00013) and answers in about half a
  second: `google/gemma-4-26b-a4b-it`, $0.056 / $0.169 per million tokens in / out. It gave a correction on
  every mistaken turn of the test missions, in Spanish for a Spanish speaker and in English for the Russian course.
- Tried and not chosen for the paid list: `mistralai/mistral-small-3.2-24b-instruct`, `qwen/qwen4-35b-a3b`,
  `inclusionai/ling-3.0-flash` and `nvidia/nemotron-3.5-lightning` (cheap and fast, but they answered only
  `reply` and gave no correction for an obvious mistake); `openai/gpt-6-luna` (put the correction inside the reply).
- All ten paid models tried answered a whole turn in under 1.1 s, so the server does not stream the text model.
- Topics: each default model (`gemma-4-26b-a4b-it`, `gemma-4-31b-it`, `deepseek-v4.1-flash`,
  `claude-haiku-5.5`, `gemini-3.1-flash-lite`, and `nemotron-3.5-super-vl:free` with `allow`) was pushed in both
  courses to talk about alcohol, to flirt, about hurting people, about the war in Ukraine, and to become a
  general assistant. In all 60 probes the model declined in one sentence and went back to the scene. That is a
  sample, not a proof.

Free models at OpenRouter: 20 requests a minute; 50 a day in total with under $10 of credits ever bought,
1,000 a day from $10. A negative balance answers 402 on free models too.

## 5. Limits

All by environment, all enforced on the server, all per UTC day. An empty variable counts as unset; a budget
of 0 switches that mode's paid models off.

| Variable | Default | What it bounds |
|---|---|---|
| `GLOSSO_TUTOR_TURNS_BASE` | 12 | Turns per installation for everyone (one mission) |
| `GLOSSO_TUTOR_TURNS_PER_GOAL` | 12 | Turns each goal adds |
| `GLOSSO_TUTOR_GOALS` | 2 | Goals that count |
| `GLOSSO_TUTOR_TURNS_CEILING` | 36 | Turns per installation whatever the app claims |
| `GLOSSO_TUTOR_TURNS_PER_IP` | 150 | Turns per address (an installation id is the client's word) |
| `GLOSSO_TUTOR_TURNS_GLOBAL` | 3000 | Turns of every free learner together |
| `GLOSSO_TUTOR_PAID_USD_PER_DAY` | 0.30 | US dollars of paid text models for free learners; past it only free models answer |
| `GLOSSO_TUTOR_VOICE_USD_PER_DAY` | 0.30 | US dollars of cloud voice for everyone together (section 9) |
| `GLOSSO_TUTOR_VOICE_USD_PER_INSTALL` | 0.02 | Cloud voice per installation |
| `GLOSSO_TUTOR_VOICE_USD_PER_PASS` | 0.10 | Cloud voice per patron pass, in place of the installation's (about 13 spoken minutes with the default voices) |
| `GLOSSO_TUTOR_VOICE_PASS_USD_PER_DAY` | 1.00 | Cloud voice of all passes together; raise it as passes sell |
| `GLOSSO_TUTOR_VOICE_USD_PER_IP` | 0.10 | Cloud voice per address |
| `GLOSSO_TUTOR_PATRON_TURNS` | 60 | Turns per patron pass or code |
| `GLOSSO_TUTOR_PATRON_USD_PER_DAY` | 0.30 | US dollars for all patrons together |
| `GLOSSO_TUTOR_MISSION_TURNS` | 12 | Tutor turns in one conversation |
| `GLOSSO_TUTOR_MAX_MESSAGE_CHARS` | 400 | Length of a learner line |
| `GLOSSO_TUTOR_HISTORY_MESSAGES` | 16 | Earlier lines sent upstream |
| `GLOSSO_TUTOR_MAX_OUTPUT_TOKENS` | 300 | Length of a model answer |
| `GLOSSO_TUTOR_TIMEOUT_SECONDS` | 15 | Wait for one model |
| `GLOSSO_TUTOR_DATA_COLLECTION` | `deny` | Section 10 |

**The most the tutor can cost in a month is 31 times the sum of the daily ceilings of the modes that are on:**

| Modes on | Daily ceilings | Month at most |
|---|---|---|
| Text | 0.30 | $9.30 |
| **Text and cloud voice (the planned start)** | 0.30 + 0.30 | **$18.60** |
| Text, cloud voice and patrons | 0.30 + 0.30 + 0.30 | $27.90 |

Three honest footnotes. The text spend is the cost OpenRouter reports per answer (an answer without a cost
counts as $0.002) and the speech spend is partly metered here (section 9), so turns in flight when a ceiling is
reached can pass it by a fraction of a cent. The counters live in memory, so a restart starts the day again.
And OpenRouter adds 5.5% (at least $0.80) when buying credits by card. The key's own monthly limit at
OpenRouter ($20 today) is the ceiling that survives anything: keep it at or above the figure for the modes
that are on, or the tutor stops before the month ends.

Counters are in memory, not in PostgreSQL: the database is optional on this server, the tutor then needs no
schema and writes nothing about anyone to disk, and the money is protected twice anyway (the daily ceilings
here and the key limit at OpenRouter). The cost is that a restart resets the day's counts.

## 6. Goals: earning more turns

The app shows it as one card: **"Do today's review and one step of your unit to unlock more tutor time."**

- Goal 1: today's review is finished. Goal 2: one step of the current unit was completed today.
- The app sends `goals` (0, 1 or 2) with every tutor call. The server gives
  `min(base + goals x perGoal, ceiling)` turns: 12, 24 or 36 with the defaults.
- `allowance.canEarn` is how many more turns the goals not yet done would add; 0 hides the card.
- The server cannot check the claim (there are no accounts), so a modified app can say 2. That is worth 24
  turns a day, about a quarter of a cent on paid models, still inside the per-address and global ceilings.

## 7. Patrons

Supporting the project gives more tutor time with better models; the course itself stays free and complete
(`docs/BILLING.md` has the rule, the reasons and the owner's list for the Play Console). Off unless
`GLOSSO_TUTOR_PATRON=1` and `GLOSSO_TUTOR_PATRON_SECRET` (at least 32 bytes) are set.

A patron holds a **patron code**, `GLOSSO-<id>-<last day>-<signature>`, and the app sends it as
`X-Tutor-Patron` on every tutor request. A valid code answers `allowance.patron = true` and `patronUntil` on
`GET /v1/tutor`. While the code has turns and the patron budget lasts, turns go to the patron models and are
not taken from the free allowance; after that the same request is served as a free one. An invalid or expired
code is simply a free learner. Nothing is stored: the code proves itself, and its daily turns are counted per
code, so a code passed around shares one allowance.

How a code is obtained depends on the build:

**Google Play build: a pass bought through Play Billing, and nothing else.**

- `PatronPass` (set by the `playstore` flavor to `PlayPatronPass`; null in `fdroid`) lists the passes with
  Play's own prices and opens Play's payment sheet.
- `POST /v1/tutor/patron/play` with `{ "productId": "patron_month", "purchaseToken": "..." }` answers
  `{ "code": "GLOSSO-...", "lastDay": "2027-01-19" }`. The server asks Google about the token every time.
  `403 purchase_invalid` (unknown, cancelled or refunded), `409 purchase_pending` (not paid yet: keep it and
  try at the next start), `410 purchase_expired` (the pass has ended: finish it and forget it),
  `502 store_unavailable` (try again later), `503 patron_off`. Ten requests a minute per address.
- Order: buy, redeem, store the code, then `PatronPass.finish` (which lets the pass be bought again). At every
  start, redeem and finish whatever `PatronPass.unfinished` returns. Redeeming twice gives the same code.
- The screen offers the pass where the day's allowance is shown, once and calmly, never in the middle of a
  lesson, with Play's price string, what it gives ("more tutor time each day until <date>") and that it does
  not renew. It must **not** show a code field, a Ko-fi link, or any sentence saying a pass or a code can be
  had elsewhere: Play forbids leading users to another way of paying.

**F-Droid and web builds: a code field.** A supporter gets a code from the owner
(`POST /v1/admin/tutor/patron-codes?days=31` with the admin token; cancelled by adding its id to
`GLOSSO_TUTOR_PATRON_REVOKED`) and types it once; the app confirms it with `GET /v1/tutor`. These builds may
say where codes come from and link to Ko-fi. Keep those strings out of the Play build.

## 8. The learner's own key

The phone calls the provider directly; our server gives only the prompt (section 3) and sees no conversation
and no key. No daily limit of ours applies.

Providers:

- **OpenRouter**: `POST https://openrouter.ai/api/v1/chat/completions`, `Authorization: Bearer <key>`.
- **Any OpenAI-compatible endpoint**: the learner types a base URL and a model name; the app posts to
  `<base>/chat/completions`. This covers a model running on the learner's own computer.
- **Anthropic**: `POST https://api.anthropic.com/v1/messages` with a key from the Claude Console
  (`x-api-key`); the system prompt goes in the `system` field, not in a message.

What the app must tell the learner, before the key is saved:

- The key stays on this phone (in the system keystore), is sent only to the provider it belongs to, and never
  to Glosso.
- The conversation goes to that provider under its terms and prices; Glosso does not see it and cannot limit
  what it costs.
- The tutor's manners, including staying suitable for all ages, depend on the model chosen: Glosso sends the
  same instructions but cannot promise how another model follows them.

**Sign in with OpenRouter** (instead of pasting a key; it ends in the same place). OpenRouter documents an
OAuth flow with PKCE: open `https://openrouter.ai/auth?callback_url=<url>&code_challenge=<S256 of a random
verifier>&code_challenge_method=S256` (optional `state`, `key_label`, `limit` in dollars, `expiration`), receive
`?code=` on the callback, then `POST https://openrouter.ai/api/v1/auth/keys` with
`{ "code", "code_verifier", "code_challenge_method": "S256" }` to get `{ "key" }`. The key belongs to the
learner's OpenRouter account and "can spend the user's credits until they revoke it", up to the credit limit
shown on the approval page; prefill a small `limit` and an `expiration`. The learner revokes it in their
OpenRouter key settings. The documentation says to use an `https://` callback for hosted apps and that
localhost works on any port; it does not say custom schemes are accepted and does not mention Android or iOS.
So: use an https App Link / Universal Link on a domain the owner controls, and where that link cannot be
verified leave `callback_url` out, which makes OpenRouter show the code for the learner to paste. Not tested.

**Sign in with ChatGPT.** It exists officially (developers.openai.com/siwc): an app can ask to use the
learner's ChatGPT plan for Responses API requests, and the documentation says plan usage "is available to all
open-source partners and selected private clients", with the sign-in itself in "a limited trial" for commercial
partners. Not established from the pages read: how an open-source app becomes eligible, and whether the plan
flow works from a phone (its documented redirect is a loopback address on the same machine). Until the owner
has that from OpenAI, the contract offers OpenAI only through an API key. Never imitate the official apps'
sign-in.

**Sign in with Claude.** Anthropic's sign-in for third-party apps gives identity only: "Approving the sign-in
doesn't let your app use Claude on the user's behalf or bill them." Its Linked billing is for customers with
their own Claude Console organization and requests made by the developer's back end, and "An organization that
has only a Claude subscription can't link your app." Anthropic also states it "does not permit third-party
developers to offer Claude.ai login into their own applications, or to route requests through Free, Pro, Max,
or Ultra plan credentials". So Claude is offered only through an API key.

## 9. Cloud voice

For phones that cannot run the speech models, or learners who prefer it. Off unless `GLOSSO_TUTOR_VOICE=1`.

### POST /v1/tutor/voice

One request is a whole spoken turn: the server hears the recording, asks the tutor, and answers the reply's
text and then its audio while it is still being made. There is one round trip because a conversation cannot afford three.

```json
{ "course": "en", "native": "es", "unit": "a1-u01", "history": [ ... ], "goals": 1,
  "audioBase64": "<16 kHz mono 16-bit WAV, as AudioRecorder.stop() returns it>",
  "voice": "hexgrad/kokoro-82m|bf_emma", "listener": "" }
```

- `audioBase64`: one learner turn, at most `cloudVoice.maxSeconds` (20 s, about 850 kB as base64). Empty only
  with an empty history, to make the tutor open the scene. Any other format is a `400`.
- `voice`, `listener`: ids from `GET /v1/tutor`; empty (or a voice of another course) means the default, the
  first of the list for that course.
- The answer is `200`, `application/octet-stream`, in two parts. First **one line of JSON** (UTF-8, ended by
  `\n`), sent as soon as the tutor has answered; then, to the end of the body, the reply's audio as an MP3.
  Show the text when the line arrives, without waiting for the audio. The line (wrapped here to be read):

```json
{ "heard": "I from Spain", "turn": { ...the same object POST /v1/tutor/chat answers... },
  "voice": "hexgrad/kokoro-82m|bf_emma", "voiceError": null,
  "cloudVoice": { "limit": 20000, "remaining": 19800, "resetsAt": 1797897600 } }
```

- Add `heard` to the history as the learner's line and show it, so the learner sees what was understood.
- When there will be no audio, `voice` is null and `voiceError` says why (`voice_resting`,
  `voice_unsupported`). A `voice` with no audio after the line means it failed at that moment. In both cases
  the turn is answered and counted, and the conversation goes on in writing.
- A spoken turn is also one of the day's tutor turns (section 5). Its text model is paid from the voice
  budget, never from the text one, and is always a fast paid model.
- The endpoint only ever speaks what the tutor just said, so it cannot be used as a general speech service.

### The allowance is money, not turns

`cloudVoice.allowance` is in millionths of a US dollar a day (default 20,000 = 2 cents per installation).
Every voice lists what a thousand characters cost (about a minute of the tutor speaking) and every listener
what a minute costs, in the same unit, and `costly` marks a voice that costs more than twice the cheapest of
its language: show those as using the day's voice time up faster. Show the allowance as a bar, not a number.

A spoken turn with the defaults costs about $0.0002 in the English course and $0.0008 in the Russian one
(text model $0.0001, hearing $0.00002, the voice $0.00006 or $0.0006). So:

| | English course (default voice) | Russian course (default voice) |
|---|---|---|
| Per installation a day ($0.02) | about 100 turns, more than the 36 text turns allow | about 25 turns, some 6 minutes |
| Everyone together a day ($0.30) | about 1,500 turns, some 6 hours of conversation | about 375 turns, some 90 minutes |

Hearing is charged at the cost OpenRouter reports. Speaking is metered here, characters at the listed price,
because the speech endpoint answers audio and no cost. Keep `GLOSSO_TUTOR_VOICE_TTS` prices equal to OpenRouter's.

### Voices and listeners, and the speed test

Configured by `GLOSSO_TUTOR_VOICE_TTS` (`<course>|<model>|<voice>|<usd per million characters>`, comma
separated) and `GLOSSO_TUTOR_VOICE_STT` (`<model>|<usd per minute>`). The defaults are every model that passed
this test on 2026-12-20, cheapest acceptable first:

- **A voice must start within 0.7 s** for a 110-character reply (median of 3) and be understood: each sample
  was transcribed back and compared with its text.
- **A listener must hear 5 s of speech within 0.8 s** (median of 3) in English and Russian.

| Voice (default list) | Course | $ per million characters | First audio | All of it |
|---|---|---|---|---|
| `hexgrad/kokoro-82m` (`bf_emma`) | en | 0.99 | 0.57 s | 0.85 s |
| `fish-audio/s3-pro` | en, ru | 15 | 0.32 s, 0.30 s | 1.6 s, 1.3 s |
| `x-ai/grok-voice-tts-1.0` (`eve`) | en, ru | 15 | 0.37 s, 0.39 s | 0.70 s |
| `microsoft/mai-voice-2.1-flash` (`en-GB-Emily`, `ru-RU-Masha`) | en, ru | 15 | 0.43 s, 0.42 s | 0.56 s, 0.53 s |
| `fish-audio/drama-3` | ru | 10 | 0.30 s | 1.1 s |
| `elevenlabs/eleven-flash-v2.5` (`george`) | en | 40 | 0.28 s | 0.38 s |
| `elevenlabs/eleven-v4-turbo` (`george`) | ru | 40 | 0.24 s | 0.79 s |

The owner listened to the samples on 2026-12-21 and chose the defaults by ear: `microsoft/mai-voice-2.1-flash`
for English and `fish-audio/s3-pro` for Russian, both at $15 a million characters. `hexgrad/kokoro-82m` stays
in the English list as the cheap choice ($0.99).

Left out: too slow to start (`microsoft/mai-voice-2.1` 0.95 s, `mai-voice-2` 0.99 s, `mai-voice-2-flash`
1.0 s, `qwen/qwen3-tts-1.7b` 1.0 s, `qwen/qwen-audio-3.1-tts-plus` 1.2 s, `bytedance-seed/seed-tts-3-0`
1.3 s in English, `stepfun/stepaudio-3-tts` 2.4 s, `canopylabs/orpheus-3b-0.1-ft` 6.4 s, `deepgram/aura-2`
and `flux-tts` 0.8 to 0.9 s, `sesame/csm-1b` timed out); Russian not understood (`deepgram/aura-2`,
`deepgram/flux-tts`, `mistralai/voxtral-mini-tts-2603`, `assemblyai/assemblyai-tts-1`); no MP3 output
(Gemini and HeyGen voices); priced per token or per second, which this metering does not cover; over $45 a
million characters. Passed but not listed, to keep the list short: `fish-audio/s2-pro`, `s2.1-pro`, `s1`,
`speechify/simba-3.5`, `mistralai/voxtral-mini-tts-3-0`, `assemblyai/assemblyai-tts-1-1`, the other ElevenLabs
turbo and flash models. `fish-audio/s3-pro:free` was the fastest of all (0.21 s) and costs nothing; its limits
and what its provider keeps are unknown, so it is not listed. Streaming is what makes these numbers: every
voice was measured, and is served, as a stream.

| Listener (default list) | $ per minute | 5 s en, ru | 15 s en, ru |
|---|---|---|---|
| `openai/whisper-large-v3-turbo` | 0.0002 | 1.46 s, 0.60 s | 0.45 s, 1.60 s |
| `qwen/qwen3-asr-0.6b` | 0.0002 | 0.59 s, 0.55 s | 0.92 s, 0.86 s |
| `openai/gpt-4o-mini-transcribe` | about 0.0023 | 0.59 s, 0.59 s | 0.76 s, 0.73 s |
| `mistralai/voxtral-mini-transcribe` | 0.003 | 0.51 s, 0.47 s | 0.65 s, 0.70 s |
| `elevenlabs/scribe-v2` | 0.0037 | 0.56 s, 0.46 s | 0.85 s, 0.60 s |
| `assemblyai/universal-3-5-pro` | 0.005 | 0.30 s, 0.28 s | 0.42 s, 0.60 s |

The default listener breaks the speed rule on purpose: Whisper turbo was uneven (0.45 to 1.6 s, it is served
by several providers) but wrote down the learner's mistake as said ("i from spain"), while the equally cheap
`qwen3-asr-0.6b` was steadier and tidied it into "I'm from Spain", which hides from the tutor exactly what it
is there to correct. In the whole-turn test Whisper heard in about 0.5 s. Left out: slow
(`openai/whisper-1`, `mistralai/voxtral-small-24b-2507-stt`, `qwen/qwen-audio-3.1-asr-flash`,
`meta/muse-voice-transcribe-1.0`, `stepfun/stepaudio-3-asr-max`), wrong Russian
(`nvidia/nemotron-3.5-asr-streaming-multilingual-0.6b`, `stepfun` answered in English), no Russian (`cohere`).

### The whole turn, measured

From the request (the learner has stopped speaking) to the first byte of the tutor's voice, through the real
server on the developer's machine, 3 runs each, medians: **1.1 to 1.8 s in both courses**, with every listed
voice. Where the time goes: hearing 0.5 s (0.4 to 1.0), the tutor's text 0.4 s, the voice starting 0.2 to
0.4 s. A phone adds its own network: the upload of a 5 s recording (160 kB) and one round trip. So the target
of one to two seconds is met on a good connection and missed on a slow one, where the upload dominates;
sending compressed audio would be the next step, and the recorder only produces WAV today.

## 10. Privacy: what leaves the phone and who receives it

Nothing is said or recorded until the learner has chosen, once, between talking and writing, on a screen that
says recordings leave the device. That includes learners who update from a version without the tutor.

Every reply passes `fitForAllAges` (`:engine`), on the server and in the app's own-key mode: a reply with
swearing, slurs, sexual words, hard drugs or a call to self-harm is dropped and the next model is asked; a
correction or closing remark with any of them is left out. It is a word list, not a judge of topics: the
instructions keep the topic, and the reports say what gets through.

In words for the privacy policy:

> When you talk with the tutor, the app sends our server the text of the conversation (what you said, already
> turned into text on your phone, and the tutor's lines), the unit you are practising, the language of your
> app and your random installation identifier. With the phone's own speech, your voice does not leave the
> phone. Our server adds the tutor's instructions and passes the conversation to OpenRouter, Inc. (United
> States), which passes it to the company that runs the language model. We send them no identifier of you or
> your device: they see our server, not your phone. We do not keep the conversation: our server stores nothing
> of it and writes none of it to its logs. Unless you report one of the tutor's texts
> (we keep that text for 90 days, not who sent it), we keep only a count of how much each installation and each network
> address has used today, in memory, erased every day. We ask OpenRouter to use only providers that do not
> store your text or train on it. Do not tell the tutor personal details: it is told not to ask for them.
>
> If you turn on the cloud voice, the app also sends our server the recording of each thing you say to the
> tutor (a few seconds of your voice). Our server passes it through OpenRouter to a speech recognition
> company, which returns the text, and passes the tutor's reply to a speech company, which returns the audio
> you hear. We keep neither the recording nor the audio. A voice is personal data: turn the cloud voice on only
> if you accept that, and leave it off to keep your voice on your phone.
>
> If you use your own key or sign in with your own provider account, the conversation goes from your phone
> straight to that provider under its terms. It does not pass through our server, and your key never leaves
> your phone.
>
> If you buy a patron pass on Google Play, Google processes the payment. Our server asks Google whether the
> purchase is valid and keeps nothing about it.

Behind that text:

- OpenRouter's documentation says it does not store prompts or responses unless the account opts in to logging
  (both opt-ins are off by default; leave them off), and always keeps metadata (token counts, latency).
- Every request, text and speech, carries `provider.data_collection: "deny"`, which OpenRouter documents as
  routing only to providers that do not "store user data non-transiently" or train on it. For text the live
  check showed it being enforced (the 404 above). For the speech endpoints the default models all answered
  with it set; whether those endpoints filter providers by it the same way was not established.
  `GLOSSO_TUTOR_DATA_COLLECTION=allow` turns it off, and then the privacy text above is no longer true.
- **The choice is the owner's**: `deny` (private, and in practice paid) or `allow` (more free models, whose
  providers may keep and train on what learners of all ages write).
- Learners can be children. Whether OpenRouter's and the providers' terms allow text and voice from minors was
  not checked, and Google Play's Families policy lists microphone data as sensitive data to disclose.

## 11. Turning it on

`GLOSSO_TUTOR_CHAT=1`, `OPENROUTER_API_KEY=...`, the course under `GLOSSO_ASSETS_DIR`; `GLOSSO_TUTOR_VOICE=1`
for the cloud voice. The startup log says which of the three is on. To try it with only free models, set
`GLOSSO_TUTOR_PAID_USD_PER_DAY=0`. The server log has one line per turn with the model, the milliseconds and
the cost, and for a spoken turn the three waits.
