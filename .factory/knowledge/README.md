# agent-everywhere — project knowledge

Agent Everywhere brings the owner's own opencode agent to wherever the owner is: at the
desk, on the phone, and in the car through Android Auto. The agent stays the same; only the
channel changes. One installation, one person.

This repository holds the layer between the device and the opencode service on the
Raspberry Pi: the Python bridge (`bridge.py`), the project docs (`docs/`), a small MCP
search (`tools/mcp/`), and from this slice on the Kotlin app modules `shared`, `app`, `car`, `desktop`.

The condensed knowledge for factory runs lives here:

- `decisions.md` — settled decisions and why.
- `api.md` — opencode service API, field paths, timing numbers, bridge contract.
- `app.md` — app modules, Android Auto templates, voice path, build and test setup.
- `design.md` — design sources, tokens, brand state and the implementation contract.

The long form lives in `docs/`; `STRATEGY.md` is the vision and wins when a ticket conflicts.
Everything committed is in English. Python is standard library only.

Checks in the repo:

    python3 -m py_compile bridge.py tools/mcp/server.py
    python3 -m unittest discover -s tests -v

Both run in under a second on the Pi and in `.github/workflows/check.yml`.
