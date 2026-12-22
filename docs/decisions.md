# Decisions

Recorded so they are not renegotiated in every session. The date is the day of the decision.

## E1 · No Alexa skill (28.11.2026)

A dedicated skill would have eight seconds for the answer, requires a maintained language
model for free sentences, and an endpoint that Amazon reaches from the internet.

Rejected. The Echo stays at most a speaker for announcements.

## E2 · The agent remains the brain (29.11.2026)

No realtime language model leads the conversation. Otherwise the own agent with its
knowledge base would be just a tool that is occasionally called.

Consequence: no interruptions mid-sentence, but the agent works with full knowledge.

## E3 · Sessions instead of one fixed conversation (29.11.2026)

The app lists the existing opencode sessions, creates new ones and continues existing ones.
Also by voice in the car.

## E4 · Inputs belong to the session (29.11.2026)

When a session starts or resumes, what comes along is chosen: microphone, camera, both,
nothing. No automatic location detection, because guessing wrong is worse than asking.

## E5 · Accompany the wait (29.11.2026)

Receipt, interim update, then the answer sentence by sentence. With thirty seconds of
knowledge search, silence is unpleasant, and there is no realtime model (see E2).

## E6 · Speech local on the Pi (29.11.2026)

Vosk for recognition, Piper for output. Free, no audio leaving the house, the same sound on
every channel. If the recognition rate is not enough, only that one part is swapped.

## E7 · Android first (29.11.2026)

Order: phone and car, then desktop. The car has the hardest constraints; if it runs there,
the rest is UI over the same interface.

## E8 · Kotlin with Compose Multiplatform (29.11.2026)

One language for Android, desktop and later iPhone. The car module is Android anyway, so
everything lives in one project.

TypeScript would have worked for phone and desktop, but not for the car screen.

## E9 · Build on GitHub Actions (29.11.2026)

Two thousand minutes per month for private repositories, unlimited for public ones. The Pi
cannot handle an Android build. Going public remains an option if the minutes do not last.

## E10 · Install the package directly (29.11.2026)

No store for the phone, no review. Corrected 2026-12-20: Android Auto does not list a
sideloaded Car App Library app on a normal car head unit. Its validator denies
`template`/`messaging` apps whatever the "Unknown sources" developer option says; Google
documents that the option does not apply to apps built with the Car App Library
(https://developer.android.com/training/cars/testing). For the car icon there are two paths:
the Play internal testing track (Play Console account, signed with the same fixed keystore;
templated messaging apps are allowed on internal and closed testing tracks) or a developer
head unit (AAWireless in developer mode; Desktop Head Unit for tests on the computer). See
`operations.md`, "Android Auto launcher". Chosen on 2026-12-20: the Play internal testing
track. The repo builds the signed release AAB with API 36 and documents the console steps;
the owner sets up the Play Console account and app. Play Store for everyone later.

## E11 · Gestures later (29.11.2026)

The context card has a field for features; it stays empty for now.

## E12 · Own project knowledge in the repository (29.11.2026)

The knowledge about this project lives as Markdown under `docs/`, with a small MCP server
under `tools/mcp/` in front of it. Not in the machine's general knowledge base, because it
should travel with the code.

## E13 · MIT license (29.11.2026)

The project is published under the MIT license.

## E14 · Markdown SVG subset (22.12.2026)

Inline and linked Markdown SVGs are drawn natively on the Compose canvas from
presentation attributes and inline `style` attributes (plus styles inherited down the
element stack). A `<style>` block with CSS class selectors is not resolved, and gradient
or pattern paint references such as `fill="url(#grad)"` are not painted. An unsupported
paint value falls back to `currentColor` instead of drawing nothing, so callers should
carry every fill, stroke and font style as an attribute or inline `style` on the element
and avoid CSS classes and gradients.
