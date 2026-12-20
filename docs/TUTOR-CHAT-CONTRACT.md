# Tutor chat contract

The conversation tutor: a learner holds the speaking mission of a course unit with a model that plays the
other person. The server half is `server/src/main/kotlin/com/glosso/server/tutor/`; the prompt is
`server/src/main/resources/tutor/chat.md`. The app half is not built yet: this file is what it is built against.

## 1. Rules that do not move

- **The server sees and returns text only.** The phone turns speech into text and text into speech with
  models the learner downloads. The app must work fully this way; cloud voice (section 9) is an option on top.
- **The client never supplies instructions.** A request names a course, an interface language and a unit; the
  server writes the prompt from the course files under `GLOSSO_ASSETS_DIR`
  (`content/<course>/course/<native>/syllabus.json` and `<LEVEL>/uNN.json`). Unknown JSON fields are dropped,
  and a history line whose role is not `tutor` or `learner` is a `400`.
- **Nothing is stored.** The server keeps no conversation, writes none to its log (only the model id, the
  time and the cost of a turn) and holds only the day's counters, in memory.
- **Off by default.** The tutor answers only with `GLOSSO_TUTOR_CHAT=1` and `OPENROUTER_API_KEY` set.
- The day of every limit is the UTC day.

## 2. Who pays: the modes

| Mode | Who pays | Limits | What passes through our server | State |
|---|---|---|---|---|
| Free | The owner, capped | Per installation, per address, global turns, global paid spend (section 5) | The conversation text, on its way to OpenRouter | Server built |
| Patron | The owner, from support money, capped apart | Per code and a patron spend ceiling (section 7) | The same | Server built; see the Google Play warning in section 7 |
| Own key | The learner | None of ours; the provider's | Only `GET /v1/tutor/prompt` (no conversation) | Prompt endpoint built; app half in section 8 |
| Sign in with OpenRouter | The learner | The limit the learner sets on the key | The same as own key | App only; section 8 |
| Sign in with ChatGPT | The learner's ChatGPT plan | The plan's | The same as own key | Exists officially, not designed; section 8 |
| Sign in with Claude | Not possible for model calls | | | Section 8 |
| Cloud voice | The owner, capped apart | Section 9 | Audio | Designed only |

## 3. Endpoints

All take `X-Device-Id` (the installation id, as everywhere) and `X-Api-Key` when the server has
`GLOSSO_API_KEY`. Responses are `Cache-Control: no-store`.

### GET /v1/tutor?goals=N

Whether the tutor is on, and today's allowance. Call it before showing the tutor entry.

```json
{
  "allowance": { "limit": 24, "remaining": 23, "canEarn": 12, "patron": false, "resetsAt": 1797897600 },
  "maxTurns": 12,
  "maxMessageChars": 400,
  "patronUntil": null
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
  "correction": "Se dice \"I'm from Spain\": falta el verbo to be.",
  "done": false,
  "didWell": null,
  "workOn": null,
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
- A turn can take up to about 45 seconds in a bad moment (three models tried, 15 s each); normal is a few seconds.

### Errors

Every tutor error is `{ "error": "...", "code": "...", "allowance": { ... } | null }`. Switch on `code`.

| HTTP | `code` | Meaning | What the app shows |
|---|---|---|---|
| 503 | `tutor_off` | Not enabled on this server | Hide the owner's tutor |
| 400 | `bad_request` | Missing id, malformed body, text too long, a role other than `tutor`/`learner` | A bug: log it |
| 404 | `unknown_unit` | No such course or unit on the server | "This mission is not available yet" |
| 429 | `install_limit` | This installation used today's turns | With `allowance.canEarn > 0`: the goal card ("do today's review and one step of your unit to unlock N more"). With 0: "come back tomorrow" |
| 429 | `ip_limit` | Too many turns from this network today | "Come back tomorrow" |
| 429 | `tutor_resting` | The global ceiling is reached, or the free models are used up and the paid budget is spent | "The tutor is resting until tomorrow", and offer the own-key mode |
| 502 | `tutor_unavailable` | The models failed for another reason | "Try again in a moment"; the turn was not counted |
| 429 | (plain body) | More than 20 turns a minute from one address | Wait a few seconds |

A refused turn is never counted. Show `allowance.remaining` as "N turns left today" and `resetsAt` (epoch
seconds) as the time it starts again.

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
text); cap the answer at `maxOutputTokens`. The model answers one JSON object
`{"reply", "correction", "done", "did_well", "work_on"}` (snake case here, as the model writes it): take the
text from the first `{` to the last `}`, and treat an answer without `reply` as a failed turn.

## 4. Models

OpenRouter chat completions, one model per attempt, at most three attempts a turn. Order: the free list, then
the paid list while the day's paid budget lasts. A model that answers 402 or 429 is left alone for
`GLOSSO_TUTOR_COOLDOWN_SECONDS` (15 min); one that times out or errs, for one minute; an answer that is not the
reply object moves to the next model.

| Variable | Default | Why |
|---|---|---|
| `GLOSSO_TUTOR_FREE_MODELS` | `google/gemma-4-31b-it:free`, `google/gemma-4-26b-a4b-it:free`, `nvidia/nemotron-3.5-super-vl:free` | The free variants on 2026-12-20 that are general multilingual chat models and do not force reasoning (reasoning spends the output cap and the seconds). The other free ones are coding or agent models, or too small |
| `GLOSSO_TUTOR_PAID_MODELS` | `google/gemma-4-26b-a4b-it` ($0.056 / $0.169 per million tokens in / out), `mistralai/mistral-small-3.2-24b-instruct` ($0.075 / $0.20) | The same family as the free default, so the tutor does not change character when the free quota ends, and a second vendor |
| `GLOSSO_TUTOR_PATRON_MODELS` | `anthropic/claude-haiku-5.5`, `openai/gpt-6-luna` (both $0.10 / $0.50), `google/gemma-4-31b-it` | Section 7 |

Prices and ids were read from `GET https://openrouter.ai/api/v1/models` on 2026-12-20; they change, so check
them when enabling. A turn is about 1,900 tokens in and 150 out: about $0.00013 on the paid default.

Free models at OpenRouter: 20 requests a minute; **50 a day in total with under $10 of credits ever bought,
1,000 a day from $10**. So buying $10 of credits once is what makes the free mode real, and that $10 is also
the money the paid fallback spends. A negative balance answers 402 on free models too.

Not verified (no key on this machine): how well these models tutor in Russian and English, and whether the
free endpoints accept `data_collection: deny` (section 10). The live check in section 11 answers both.

## 5. Limits

All by environment, all enforced on the server, all per UTC day. An empty variable counts as unset; a paid
budget of 0 switches the paid (or patron) models off.

| Variable | Default | What it bounds |
|---|---|---|
| `GLOSSO_TUTOR_TURNS_BASE` | 12 | Turns per installation for everyone (one mission) |
| `GLOSSO_TUTOR_TURNS_PER_GOAL` | 12 | Turns each goal adds |
| `GLOSSO_TUTOR_GOALS` | 2 | Goals that count |
| `GLOSSO_TUTOR_TURNS_CEILING` | 36 | Turns per installation whatever the app claims |
| `GLOSSO_TUTOR_TURNS_PER_IP` | 150 | Turns per address (an installation id is the client's word) |
| `GLOSSO_TUTOR_TURNS_GLOBAL` | 3000 | Turns of every free learner together |
| `GLOSSO_TUTOR_PAID_USD_PER_DAY` | 0.30 | US dollars of paid models for free learners; past it only free models answer |
| `GLOSSO_TUTOR_PATRON_TURNS` | 60 | Turns per patron code |
| `GLOSSO_TUTOR_PATRON_USD_PER_DAY` | 0.30 | US dollars for all patrons together |
| `GLOSSO_TUTOR_MISSION_TURNS` | 12 | Tutor turns in one conversation |
| `GLOSSO_TUTOR_MAX_MESSAGE_CHARS` | 400 | Length of a learner line |
| `GLOSSO_TUTOR_HISTORY_MESSAGES` | 16 | Earlier lines sent upstream |
| `GLOSSO_TUTOR_MAX_OUTPUT_TOKENS` | 300 | Length of a model answer |
| `GLOSSO_TUTOR_TIMEOUT_SECONDS` | 15 | Wait for one model |
| `GLOSSO_TUTOR_DATA_COLLECTION` | `deny` | Section 10 |

**The most the tutor can cost in a month** is 31 x (`GLOSSO_TUTOR_PAID_USD_PER_DAY` +
`GLOSSO_TUTOR_PATRON_USD_PER_DAY`): **$9.30 with the defaults and no patron secret, $18.60 with patrons on.**
Three honest footnotes: the spend is counted from the cost OpenRouter reports per answer (US dollars; an answer
without a cost counts as $0.002), so the turns in flight when the ceiling is reached can pass it by a fraction
of a cent; the counters live in memory, so a restart starts the day again; and OpenRouter adds 5.5% (at least
$0.80) when buying credits by card. For a ceiling that survives anything, also set a monthly credit limit on
the API key at OpenRouter to the same number.

Counters are in memory, not in PostgreSQL: the database is optional on this server, the tutor then needs no
schema and writes nothing about anyone to disk, and the money is protected twice anyway (the daily ceiling
here and the key limit at OpenRouter). The cost is that a restart resets the day's counts.

## 6. Goals: earning more turns

The app shows it as one card: **"Do today's review and one step of your unit to unlock more tutor time."**

- Goal 1: today's review is finished. Goal 2: one step of the current unit was completed today.
- The app sends `goals` (0, 1 or 2) with every tutor call. The server gives
  `min(base + goals x perGoal, ceiling)` turns: 12, 24 or 36 with the defaults.
- `allowance.canEarn` is how many more turns the goals not yet done would add; 0 hides the card.
- The server cannot check the claim (there are no accounts), so a modified app can say 2. That is worth 24
  turns a day, about a third of a cent on paid models, still inside the per-address and global ceilings.

## 7. Patrons

A supporter gets a code from the owner and types it into the app once; the app stores it and sends it as
`X-Tutor-Patron` on `GET /v1/tutor` and `POST /v1/tutor/chat`. A valid code answers `allowance.patron = true`
and `patronUntil` (its last day): that is how the app confirms a code when it is entered. While the code has
turns and the patron budget lasts, turns go to the patron models and are not taken from the free allowance;
after that the same request is served as a free one. An invalid or expired code is simply a free learner.

- A code is `GLOSSO-<id>-<last day>-<signature>`, signed with `GLOSSO_TUTOR_PATRON_SECRET` (at least 32 bytes;
  without it patron codes are off). Nothing is stored: no table, no link between a code and a person or an
  installation.
- The daily turns are counted per code, so a code passed around shares one allowance.
- The owner issues one with `POST /v1/admin/tutor/patron-codes?days=31` (admin token), and cancels one by adding
  its id to `GLOSSO_TUTOR_PATRON_REVOKED`.
- The server takes no payment and neither does the app: a code is obtained elsewhere.

**Google Play.** The Payments policy requires Play's billing for digital features in the app, and forbids
leading users to another way of paying ("webviews, buttons, links, messaging, advertisements, or other calls
to action"). The exemption for tips applies only when the payment "does not grant access to any digital
content or services", so a Ko-fi donation that returns a patron code stops being a donation under that policy.
What the policy does allow is a consumption-only app, where a user uses something paid for elsewhere, with no
purchase and no pointer to it in the app. So in the Play build a bare "enter a code" field is defensible only
if the app never says where codes come from; the policy pages read do not mention redeem codes at all, so this
is a reading, not a guarantee. The clean route on Play is a Play Billing product that grants patron status,
which needs server-side purchase verification (removed in 2.5.x, see `docs/BILLING.md`). Until the owner
decides: show the code field in the F-Droid and web builds only. This also changes `docs/BILLING.md`'s promise
that a tip unlocks nothing.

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
So: use an https App Link / Universal Link on a domain the owner controls, and for builds where that link
cannot be verified (F-Droid signs with another key) leave `callback_url` out, which makes OpenRouter show the
code for the learner to paste. Not tested here.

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

## 9. Cloud voice (designed, not built)

OpenRouter does offer speech: `POST /api/v1/audio/transcriptions` (speech to text, JSON with base64 audio or
multipart; priced per second or per token) and `POST /api/v1/audio/speech` (text to speech; raw audio back;
mostly priced per character). Read on 2026-12-20: Whisper large v3 turbo at $0.0002 a minute of audio and
"99+ languages"; text to speech from $0.99 per million characters (`hexgrad/kokoro-82m`) through $4
(`heygen/heygen-voice-1-turbo`) and $15 (most) to $40-80 (ElevenLabs). There are free variants
(`fish-audio/s3-pro:free`, `heygen/heygen-voice-1-turbo:free`, `fish-audio/transcribe-2-pro:free`); their
limits were not found. A minute of conversation (30 s of learner speech, 400 characters of tutor speech) is
about $0.0005 with the cheapest voice, $0.006 with a typical one and $0.02-0.03 with ElevenLabs: between 2 and
100 times the text of the same minute. Which voices speak good Russian was not verified.

If the owner wants it, it is a second mode the learner chooses, never a replacement:

- `GLOSSO_TUTOR_CLOUD_VOICE=1`, off by default; `GET /v1/tutor` would add `cloudVoice: true`.
- `POST /v1/tutor/listen` (audio in, `{ "text" }` out) and `POST /v1/tutor/speak` (`{ "text" }` in, audio out).
  The text of `speak` must be a `reply` this server just produced (signed in the chat response), so the
  endpoint cannot be used as a free voice service.
- Its own limits: seconds heard and characters spoken per installation per day, and its own
  `GLOSSO_TUTOR_VOICE_USD_PER_DAY`, added to the monthly maximum of section 5 and never drawn from the text
  budgets. When it is spent the answer is a code `voice_resting` and the app goes back to the phone's own
  voice; the server never moves a voice request to another paid model on its own.
- Why it is not built: the speech endpoint returns audio with no cost (only an `X-Generation-Id`), so spend
  would have to be computed from characters and a configured price, and none of it could be tried without a key.

## 10. Privacy: what leaves the phone and who receives it

In words for the privacy policy:

> When you talk with the tutor, the app sends our server the text of the conversation (what you said, already
> turned into text on your phone, and the tutor's lines), the unit you are practising, the language of your
> app and your random installation identifier. Your voice does not leave the phone. Our server adds the
> tutor's instructions and passes the conversation to OpenRouter, Inc. (United States), which passes it to the
> company that runs the language model. We send them no identifier of you or your device: they see our server,
> not your phone. We do not keep the conversation: our server stores nothing of it and writes none of it to
> its logs. We keep only a count of how many turns each installation and each network address has used today,
> in memory, erased every day. We ask OpenRouter to use only model providers that do not store your text or
> train on it. Do not tell the tutor personal details: it is told not to ask for them.
>
> If you use your own key or sign in with your own provider account, the conversation goes from your phone
> straight to that provider under its terms. It does not pass through our server, and your key never leaves
> your phone.

Behind that text:

- OpenRouter's documentation says it does not store prompts or responses unless the account opts in to logging
  (both opt-ins are off by default; leave them off), and always keeps metadata (token counts, latency).
- Every request carries `provider.data_collection: "deny"`, which OpenRouter documents as routing only to
  providers that do not "store user data non-transiently" or train on it. `GLOSSO_TUTOR_DATA_COLLECTION=allow`
  turns that off and then the privacy text above is no longer true.
- **Open question.** Free endpoints are often the ones that keep or train on prompts. If the free models
  refuse requests under `deny`, the router skips them and every turn goes to the paid models inside the paid
  budget: the tutor then costs up to the ceiling instead of nothing. The owner chooses between `deny` (private,
  maybe not free) and `allow` (free, but prompts may be kept, in an app for all ages). The live check shows
  which case it is.
- Learners can be children. Whether OpenRouter's and the model providers' terms allow text from minors was not
  checked.

## 11. Turning it on, and the live check

`GLOSSO_TUTOR_CHAT=1`, `OPENROUTER_API_KEY=...`, the course under `GLOSSO_ASSETS_DIR`. Then, with only free
models (`GLOSSO_TUTOR_PAID_USD_PER_DAY=0`), hold a mission as a Spanish speaker making mistakes on an A1 unit
and one on a B1 unit with `curl` against `POST /v1/tutor/chat`, and read the server log for the model, the
seconds and the cost of each turn. This has not been run yet: there was no OpenRouter key.
