# The project

**Agent Everywhere** brings your own agent to wherever you are.

## What it is

An app on the phone, desktop and in the car that talks to the opencode service on the
Raspberry Pi. The agent is `general`, the agent of this machine with knowledge base, tools
and memory. The app is only channel and display.

## What it is not

- Not an Alexa skill and not an Amazon integration. The Echo can at most read out announcements.
- Not a realtime language model that leads the conversation. Otherwise the own agent would be just a tool.
- Not cloud speech recognition as the default. Recognition and output run on the Pi, with
  one exception: a recorded voice message is transcribed through OpenCode Go (see
  [operations.md](operations.md#voice-messages-audio)).
- Not an account service: another person runs their own installation.

## The four parts

| Part | Where | Task |
|---|---|---|
| Bridge | machine, `bridge.py` | manage sessions, context card, pass sentences on |
| Recognition and voice | Pi | audio to text, text to audio |
| App | phone and desktop | session list, talk button, history |
| Car module | Android | the same list as a template in the car |

## Numbers that shape the design

Measured on 29.11.2026 on the Pi:

| Operation | Duration |
|---|---|
| prompt accepted via the service interface | 0.45 to 0.5 s |
| answer without tools | 3.3 s |
| answer with two looks at the knowledge base | about 30 s |
| start of a separate agent process (`opencode run`) | about 40 s |

The last line is the reason the bridge talks to the running service instead of working with
`opencode run`.
