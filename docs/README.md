# Documentation

Everything an agent or a person needs to know about this project, in short Markdown files.
No vector index, no embeddings, no syncing: the files are small enough to search.

## What belongs here

Facts about the project: what the parts are called, how they work together, which numbers
were measured, where things are stuck. Decisions and their reasoning live in
`decisions.md`. Behaviour rules for agents do not belong here but in the agent definition.

## Files

| File | Content |
|---|---|
| `project.md` | what the project is and what it is not |
| `architecture.md` | the path of a sentence, the channels, the context card, waiting |
| `operations.md` | starting the bridge, access from outside, services, checking |
| `decisions.md` | decisions and their reasoning |
| `channels.md` | the three channels and their rules |
| `opencode-api.md` | interface of the service, measured times, pitfalls |
| `design.md` | design sources, tokens, theme, launcher and session icons, session kinds |
| `testing.md` | instrumented phone E2E suite, CI emulator gate, manual phone findings |

## Searching

```bash
python3 tools/mcp/server.py --search "context card"
```

Or as an MCP server in the agent. Entry in `opencode.json`:

```jsonc
{
  "mcp": {
    "servers": {
      "agent-everywhere": {
        "type": "local",
        "command": ["python3", "/home/pi/code/agent-everywhere/tools/mcp/server.py"],
        "cwd": "/home/pi/code/agent-everywhere"
      }
    }
  }
}
```

Tools of the server: `search_knowledge` and `read_knowledge`.
