# Project knowledge

## Stack

- Bridge: Python 3, standard library only (`http.server`, `subprocess`).
- Knowledge tool: small MCP server in `tools/mcp/server.py`, also standard library.
- App: planned Kotlin with Compose Multiplatform, not present yet.

## Checks

From the repository root:

```bash
python3 -m py_compile bridge.py tools/mcp/server.py
python3 -m unittest discover -s tests -v
python3 tools/mcp/server.py --search "context card" > /dev/null
```

CI runs the same commands in `.github/workflows/check.yml`.

## Conventions

- `opencode api` writes the HTTP status line (`HTTP 404 Not Found`) to stderr and the body
  to stdout. Exit code is non-zero on errors. `bridge._api` reads stderr first.
- Project documentation lives under `docs/` and is searchable through the MCP server.
  `docs/opencode-api.md` and `docs/opencode-answers.md` hold measured service behaviour.
- Bridge state defaults to `~/.local/share/agent-everywhere`, overridable with
  `AGENT_EVERYWHERE_STATE`.
- Tests load `bridge.py` via `importlib` after setting `AGENT_EVERYWHERE_STATE` to a temp dir.
