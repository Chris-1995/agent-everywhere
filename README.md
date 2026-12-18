# Agent Everywhere

Talk to your own agent wherever you are: at the desk, on the treadmill, on the phone while
walking, in the car through the speakerphone. The agent stays the same, only the channel
changes.

The brain is the running opencode service on the Raspberry Pi with agent `general` and the
knowledge base. This repository holds the layer in between: a small service on the Pi, the
app, and the project knowledge.

## State

| Part | State |
|---|---|
| Bridge (`bridge.py`) | running: list, create and delete sessions, set the channel, send a sentence |
| Reading the answer | open, see `docs/opencode-api.md` |
| Speech recognition and voice on the Pi | planned, Vosk and Piper |
| App (Kotlin, Compose Multiplatform) | skeleton, debug APK workflow (not yet run) |
| Car module (Android Auto, templates) | session list from the bridge, chat stub |
| Documentation with MCP server | present, `docs/` and `tools/mcp/` |

## Layout

```
agent-everywhere/
  bridge.py    bridge between the app and the opencode service
  app/         app for phone, desktop and car
  docs/        architecture, decisions, operations, project knowledge
  tools/       the knowledge search for agents, as an MCP server
  tests/       unit tests
```

## Starting the bridge

```bash
python3 bridge.py --port 8787
curl localhost:8787/health
curl "localhost:8787/sessions?limit=5"
```

The bridge talks to the service through `opencode api`. That brings the login along and
costs about half a second per call. A separate agent process (`opencode run`) needs about
forty seconds just to start and is unusable for a conversation.

## Why no Alexa skill

A dedicated Alexa skill would be the official path, but it has three hard drawbacks: eight
seconds for the answer, no free wording without a maintained language model, and an Amazon
developer account plus an endpoint reachable from the internet. For a conversation with an
agent that consults the knowledge base, that is the wrong frame.

## License

MIT, see `LICENSE`.
