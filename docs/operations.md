# Operations

## Bridge

In the repo the systemd unit lives at `deploy/agent-everywhere.service` and is installed as
`/etc/systemd/system/agent-everywhere.service`. It runs `bridge.py` on `127.0.0.1:8787`,
starts on boot and restarts on failure.

```bash
sudo install -m 644 deploy/agent-everywhere.service /etc/systemd/system/agent-everywhere.service
sudo systemctl daemon-reload
sudo systemctl enable --now agent-everywhere.service
systemctl status agent-everywhere.service
journalctl -u agent-everywhere.service -f
```

For a one-off run without the service:

```bash
python3 bridge.py --port 8787
```

State lives under `~/.local/share/agent-everywhere/`, overridable with
`AGENT_EVERYWHERE_STATE`. There is one JSON file per session with the channel card under
`meta/` and one with the decision card under `cards/`.

Calls:

```bash
curl localhost:8787/health
curl "localhost:8787/sessions?limit=10"
curl -X POST localhost:8787/sessions -d '{"title":"question on the treadmill","channel":"notebook"}'
curl -X POST localhost:8787/sessions/<id>/say -d '{"text":"What was in the nightly run yesterday?"}'
curl localhost:8787/sessions/<id>/channel
curl "localhost:8787/sessions/<id>/history?limit=50"
curl -X POST localhost:8787/sessions/<id>/channel -d '{"channel":"car"}'
curl -X POST localhost:8787/sessions/<id>/card -d @card.json
curl localhost:8787/sessions/<id>/card
curl -H 'Accept-Encoding: gzip' localhost:8787/sessions/<id>/card
curl -X DELETE localhost:8787/sessions/<id>
```

`POST /sessions/<id>/say` prepends the context card, posts the prompt, waits for the turn
to finish (`/api/experimental/session/<id>/wait`, subprocess timeout 120 s) and reads the
history (`order=asc&limit=50`). It returns the assistant text parts joined in order,
without reasoning parts:

```json
{"accepted": true, "answer": "…", "user": {"text": "…", "time": 1796755116879}}
```

A failed turn, a failed call or a timeout returns a non-200 status with an `error` text.

`GET /sessions/<id>/card` returns gzip when the request carries `Accept-Encoding: gzip`,
plain JSON otherwise. A missing card returns 404, a body without a `questions` list
returns 400.

## Access from outside

The bridge listens on `127.0.0.1` only. For the phone it comes to the edge through Tailscale:

```bash
tailscale serve --bg --https 8445 http://127.0.0.1:8787
```

That makes it reachable inside the tailnet at `https://opencode-server.tail310833.ts.net:8445`
and not on the open internet. Funnel stays off. Port 8443 stays with the Bewerbungen
downloads.

Check from a device in the tailnet:

```bash
curl https://opencode-server.tail310833.ts.net:8445/health
```

## Services on the machine

| Service | Port | Purpose |
|---|---|---|
| opencode | 49374 | agent, sessions, tools |
| lavish | 4387 | review surfaces |
| bridge | 8787 | this project |

## Checking

```bash
python3 -m py_compile bridge.py
python3 -m unittest discover -s tests -v
```
