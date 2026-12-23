# agent-everywhere Strategy

## Vision

<!-- vision: author-approved 2026-12-23 -->

agent-everywhere exists so that the agent that already knows this machine can be talked to from wherever its owner is.
It serves one owner per installation; another person runs their own small server and their own harness, not an account here.
It owns exactly one thing: the channel between a device and the running session.
The app always connects to a server: an installation is one small server with a mostly harness-independent bridge, and the harness it runs is a setting, one per installation, opencode with agent general today and Claude Code or Codex among the next to support.
How it is reached - the phone in the local network, a public URL, or a VPN like Tailscale - is the owner's own choice.

### The agent remains the brain

The conversation runs in the owner's own harness on their server; the app is only the channel.
The harness carries all of it: skills, knowledge, tools, logins and credentials; it knows who the owner is, what they do and what they want, so answers are precise and the owner gives as little context as possible.
No model from outside leads the conversation, because then the own agent would be a tool that is occasionally called.
Choosing a model for a session changes which model the harness thinks with; the harness, its knowledge and its tools stay the same.
A fast speech model may later answer small talk and hands over the moment knowledge is needed; it never becomes the record of a conversation.
An answer may take thirty seconds; the channel shows that the agent is working and what it is doing, instead of hiding the wait.

### The answer takes the form of the surface

The client knows its screen and inputs and asks in the form its surface can show, with no stored channel card; the channel renders what the agent writes as far as its platform allows: Markdown, tables, code, images and Lavish pages, and a channel that cannot show something says so instead of pretending it can.
Android Auto is the car surface: the most is made of its templates even where their limits bite, and what it cannot show or ask is carried by the bridge or the phone.

### Speech works where it is good

Speech recognition and speech output run where they are good enough and cheap enough for the channel.
Android Auto's voice input cuts off long dictation, so the car app records the audio itself and the Pi transcribes it through a cloud model, OpenCode Go's low-cost route; the transcript enters the same turn as typed text.
Local models on the Pi stay where their quality carries, and Piper stays the local output voice; a cloud voice is allowed while the bill stays small.
Speech that leaves the house is chosen by the owner, and the owner sets a spending ceiling for cloud speech.
When the ceiling is reached, the channel downgrades to the fallback model chosen in the settings, by default the free models.
Locality is the means, not the goal; the goal is a sentence understood at a price that needs no monthly decision.

### Sessions are the subject

The harness owns every session; the app is a view of it, and lists, creates and resumes the same sessions that exist in the terminal, including sessions a factory run started.
One session is one conversation; devices are interchangeable views of it, and a session carries what happened in it, not which device opened it.
The title the harness writes names a session and picks its list icon; its kind marks a general, decision, work or factory session.
Each device keeps a local chat list so the app opens fast and still shows its chats when the bridge is away; the list caches names, previews and times, never a second answer, while the server session stays the record.
A message written while the bridge is away may be kept and sent when it returns; no answer is made up in the meantime.
Removing a chat from the local list is local; deleting the server session itself is its own confirmed action, and comes later.
When the harness asks permission to run a command or change a file, the bridge approves it without a prompt on every channel, because nobody taps a screen while driving; the action shows in the activity line, and an approval page appears only when the agent raises one.

### One codebase, one contract

Android comes first, phone and car together, because the car has the hardest rules; the phone in a mount is a full channel, and iOS stays later.
A proper desktop app is unlikely; if the notebook gets its own surface, it is our own client over the bridge, most likely a website and possibly a TUI rather than opencode's own TUI.
Every surface shares one repository, one bridge contract and the same session, decision card, chat and connection state.
A surface owns its renderer where the platform forces it: Android Auto shows templates and cannot show a phone layout, so the car keeps a small view over the same client and state.
A second implementation of the session, the decision card or the bridge is refused, even when it would be quicker that evening.
A surface counts when its own test runs against it; a feature is not done while it is verified only on another surface.

### Knowledge travels with the code

Project knowledge lives in this repository as Markdown, with a small search in front of it, so it travels with the code and a copy on another machine starts informed.
The project speaks English: code, documentation and this text.
Personal data and credentials never enter the repository.

### Scope

It is not an Alexa skill and not an Amazon integration; an Echo at most reads out an announcement.
It is not a telephone service: no number to call, no channel without an app.
It is not a realtime assistant that chats without the knowledge base.
It is not an account service with separate users: each person runs one small server, and the app and bridge are installed rather than hosted; a small group may share one installation, where every member sees and continues every session with its tools and credentials and no guest is read-only.
It is a learning project in how it is built and is meant to open to other people as a product; opening it needs the harness setting and a small server each person runs.
It does not replace the terminal or the editor; it is a way in.
It does not check who is speaking; speaker recognition is out of scope, because without reliability it only adds problems.
It does not answer from a cache; every question goes to the agent and gets thought through again, because what is wanted is new thinking, not a stored reply.
Notifications come before unprompted speech: a finished answer arrives as a notification whose tap reads the message aloud, like a chat app, and the agent speaks on its own only later.

A change aligns when it makes an existing session reachable from another place, keeps the agent as the answerer, reuses the one codebase and shows the answer as the agent wrote it.
A change should be resisted when it puts a second brain in front of the agent, adds a second implementation of the session or the bridge, deletes a server session as a side effect of removing a chat from the local list, sends audio to a service without a measured gain, checks who is talking before a command counts, or answers a question from a cache instead of from the agent.
