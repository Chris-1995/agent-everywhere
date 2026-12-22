<p align="center">
  <img src="design/agent-everywhere/assets/App-Icons/app-icon.svg" width="96" height="96" alt="Agent Everywhere app icon">
</p>
<p align="center">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="docs/images/ae-wordmark-dark.svg">
    <img src="docs/images/ae-wordmark-light.svg" width="320" alt="agent everywhere">
  </picture>
</p>

# Agent Everywhere

Talk to your own agent wherever you are: at the desk, on the treadmill, on the phone while
walking, in the car through the speakerphone. The agent stays the same; only the channel
changes.

## Screens

Mockups from the design canvas in `design/agent-everywhere/`, not captures of the built
app. They show the phone screens and the Android Auto head unit.

| Sessions | Chat |
|:---:|:---:|
| ![Session list with connection status, new-session button and device chips](docs/screenshots/sessions.png) | ![Chat with the channel card and voice input](docs/screenshots/chat.png) |
| Session list, connection status and device chips | Chat with channel card and voice button |

| Decision | Dark theme |
|:---:|:---:|
| ![Decision card with three options](docs/screenshots/decision.png) | ![Session list in the dark theme](docs/screenshots/dark.png) |
| Decision card with three options | Session list in the dark theme |

![Android Auto head unit showing the session list](docs/screenshots/head-unit.png)

Android Auto head unit, `ListTemplate`.

## A learning project

This repository is primarily a practice field for **Matt Pocock's skills** from
[AI Hero](https://www.aihero.dev/skills) ([source on
GitHub](https://github.com/mattpocock/skills)). I use it to try that workflow on a real,
growing codebase instead of a toy example: grilling and domain modeling before building, a
wayfinder decision map on the issue tracker, `to-spec` and `to-tickets`, `implement` and
`code-review`, and a local software factory that runs the tickets.

The app is what comes out of that practice. It should be useful to me and be worth
learning from; it is not a product roadmap and does not have to ship. Decisions stay in the
repository (`docs/decisions.md`, the map issue and the closed tickets), so the next round
starts with the context from the last one.

## What the project is

The brain is the running opencode service on the Raspberry Pi, with agent `general` and its
knowledge base. This repository holds the layer in between: the bridge on the Pi, the
Kotlin app modules, and the project knowledge.

The first slice is two surfaces:

- **Head unit (Android Auto):** session list, chat, decisions as list, voice input through
  Android Auto's own speech recognition.
- **Phone in a mount:** the decision page for the same card; one tap turns into a sentence
  for the agent.

## State

| Part | State |
|---|---|
| Bridge (`bridge.py`, `agent-everywhere.service`) | Running on the Pi and reachable inside the tailnet at `https://opencode-server.tail310833.ts.net:8445`: sessions, channel card, history, send and poll for the answer, decision cards and answers; see `docs/operations.md` |
| App (`shared`, `app`, `car`, `desktop`) | Gradle modules in place. Debug APK built in GitHub Actions, signed with a fixed key, at `https://opencode-server.tail310833.ts.net:8446/agent-everywhere.apk`; signed release AAB for the Play internal testing track (`agent-everywhere-release`); Compose Desktop module shares the bridge client and state and settings for bridge URL and channel |
| Car module | Session list and chat as `ConversationItem`s in a `ListTemplate` with loading, empty and error states; chat shows the latest ten messages, sends the reply text unchanged and shows a one-line activity row while a turn runs; messaging notifications with reply action and failure notice, decision list, and persistent bridge and VPN status in the header |
| Speech | Not built. The car slice uses Android Auto's own voice input and read-out; Vosk and Piper on the Pi are planned for the other channels |
| Knowledge | `docs/` with an MCP search (`tools/mcp/`); `.factory/knowledge/` is the condensed copy for software factory runs |

## Layout

```
agent-everywhere/
  bridge.py       bridge between the devices and the opencode service
  shared/         Kotlin Multiplatform: models, bridge client
  app/            Compose Multiplatform app for the phone
  desktop/        Compose Desktop notebook app over shared state and client
  car/            Android Auto module: screens and templates, depends on shared
  deploy/         systemd unit for the bridge
  docs/           architecture, decisions, operations, API notes
  tools/mcp/      knowledge search for agents, as an MCP server
  .factory/       condensed project knowledge for the software factory
  tests/          unit tests for the bridge and the knowledge search
```

## Development

Decisions are settled on the GitHub issue tracker (a wayfinder map with decision tickets);
build issues are picked one at a time by the software factory, which works in its own
worktree and opens a pull request per issue. `STRATEGY.md` is the vision and wins when a
ticket conflicts; `docs/decisions.md` keeps the earlier decisions and their reasoning.

Python needs no dependencies. The usual checks:

```bash
python3 -m py_compile bridge.py tools/mcp/server.py
python3 -m unittest discover -s tests -v
```

The bridge runs on the Pi as `agent-everywhere.service`; a quick look from the tailnet:

```bash
curl https://opencode-server.tail310833.ts.net:8445/health
```

Android builds run in GitHub Actions; `docs/operations.md` describes signing, the APK path
and the Desktop Head Unit. The phone E2E suite and the emulator gate are described in
`docs/testing.md`; a real phone is optional, the same instrumented tests run in CI.

## Why no Alexa skill

A dedicated Alexa skill would be the official path, but it has three hard drawbacks: eight
seconds for the answer, no free wording without a maintained language model, and an Amazon
developer account plus an endpoint reachable from the internet. For a conversation with an
agent that consults the knowledge base, that is the wrong frame.

## License

MIT, see `LICENSE`.
