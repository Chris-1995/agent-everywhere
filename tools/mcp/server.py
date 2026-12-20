#!/usr/bin/env python3
"""MCP server for the project documentation under docs/*.md.

No index, no embeddings: the files are small, search walks the lines.
Protocol: JSON-RPC 2.0 over stdio, one message per line.

Used as a server (this is how opencode calls it):
    python3 tools/mcp/server.py

Used by hand:
    python3 tools/mcp/server.py --search "context card"
"""

from __future__ import annotations

import json
import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
DOCS = ROOT / "docs"
PROTOCOL = "2025-06-18"
NAME = "agent-everywhere-knowledge"
VERSION = "0.1.0"

TOOLS = [
    {
        "name": "search_knowledge",
        "description": "Searches the project documentation (docs/*.md) and returns hits with path and line.",
        "inputSchema": {
            "type": "object",
            "properties": {
                "query": {"type": "string", "description": "search terms, natural language is fine"},
                "limit": {"type": "integer", "description": "at most this many hits", "default": 5},
            },
            "required": ["query"],
        },
    },
    {
        "name": "read_knowledge",
        "description": "Returns one documentation file in full (docs/**.md or .factory/knowledge/*.md), for example docs/opencode-api.md.",
        "inputSchema": {
            "type": "object",
            "properties": {"path": {"type": "string", "description": "path relative to the repository"}},
            "required": ["path"],
        },
    },
]


def _files() -> list[Path]:
    return sorted(DOCS.rglob("*.md"))


def _blocks(path: Path) -> list[tuple[int, str]]:
    """Paragraphs with their start line. Headings stay on their own."""
    text = path.read_text(encoding="utf-8", errors="replace")
    blocks, buffer, start = [], [], 0
    for number, line in enumerate(text.splitlines(), start=1):
        if not line.strip():
            if buffer:
                blocks.append((start, "\n".join(buffer)))
                buffer = []
            continue
        if not buffer:
            start = number
        buffer.append(line)
    if buffer:
        blocks.append((start, "\n".join(buffer)))
    return blocks


def search(query: str, limit: int = 5) -> list[dict]:
    terms = [w for w in re.split(r"\W+", query.lower()) if len(w) > 2]
    if not terms:
        return []
    hits = []
    for path in _files():
        for line, block in _blocks(path):
            hay = block.lower()
            score = sum(hay.count(t) for t in terms)
            if score:
                hits.append({
                    "path": str(path.relative_to(ROOT)),
                    "line": line,
                    "score": score,
                    "text": block[:1200],
                })
    hits.sort(key=lambda h: (-h["score"], h["path"], h["line"]))
    return hits[:limit]


def _as_text(hits: list[dict]) -> str:
    if not hits:
        return "No hits in the project documentation."
    parts = []
    for h in hits:
        head = f"{h['path']}:{h['line']}"
        parts.append(f"### {head}\n{h['text']}")
    return "\n\n".join(parts)


def _response(ident, result=None, error=None) -> dict:
    message = {"jsonrpc": "2.0", "id": ident}
    if error is not None:
        message["error"] = error
    else:
        message["result"] = result
    return message


def _call_tool(name: str, args: dict) -> dict:
    if name == "search_knowledge":
        query = (args.get("query") or "").strip()
        if not query:
            return {"content": [{"type": "text", "text": "query missing"}], "isError": True}
        limit = int(args.get("limit") or 5)
        return {"content": [{"type": "text", "text": _as_text(search(query, limit))}], "isError": False}
    if name == "read_knowledge":
        path = (args.get("path") or "").strip().lstrip("/")
        target = (ROOT / path).resolve()
        knowledge = (ROOT / ".factory" / "knowledge").resolve()
        docs = DOCS.resolve()
        allowed = any(root in target.parents for root in (docs, knowledge))
        if not allowed or target.suffix != ".md":
            return {"content": [{"type": "text",
                                 "text": "only docs/**.md and .factory/knowledge/*.md can be read"}],
                    "isError": True}
        if not target.exists():
            return {"content": [{"type": "text", "text": f"{path} does not exist"}], "isError": True}
        return {"content": [{"type": "text", "text": target.read_text(encoding="utf-8", errors="replace")}],
                "isError": False}
    return {"content": [{"type": "text", "text": f"unknown tool: {name}"}], "isError": True}


def answer(message: dict) -> dict | None:
    method = message.get("method")
    ident = message.get("id")
    params = message.get("params") or {}

    if method == "initialize":
        version = params.get("protocolVersion") or PROTOCOL
        return _response(ident, {
            "protocolVersion": version,
            "capabilities": {"tools": {}},
            "serverInfo": {"name": NAME, "version": VERSION},
        })
    if method in ("notifications/initialized", "initialized"):
        return None
    if method == "ping":
        return _response(ident, {})
    if method == "tools/list":
        return _response(ident, {"tools": TOOLS})
    if method == "tools/call":
        return _response(ident, _call_tool(params.get("name", ""), params.get("arguments") or {}))
    if method in ("shutdown", "exit"):
        return _response(ident, {})
    if method is None:
        return None
    return _response(ident, error={"code": -32601, "message": f"unknown method: {method}"})


def main() -> int:
    if "--search" in sys.argv:
        try:
            query = sys.argv[sys.argv.index("--search") + 1]
        except IndexError:
            print('usage: server.py --search "term"', file=sys.stderr)
            return 2
        print(_as_text(search(query)))
        return 0

    for line in sys.stdin:
        line = line.strip()
        if not line:
            continue
        try:
            message = json.loads(line)
        except json.JSONDecodeError:
            continue
        response = answer(message)
        if response is not None:
            sys.stdout.write(json.dumps(response, ensure_ascii=False) + "\n")
            sys.stdout.flush()
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
