# agent-everywhere Strategy

## Vision

<!-- vision: author-approved 2026-11-29 -->

agent-everywhere exists so that the agent that already knows this machine can be talked to from wherever its owner is.
It serves one person and one installation; another person runs their own OpenCode server, not an account here.
It owns exactly one thing: the channel between a device and the running session.
All that an installation needs in the background is a reachable OpenCode server.
How it is reached - the phone in the local network, a public URL, or a VPN like Tailscale - is the owner's own choice.

### The agent remains the brain

The conversation runs through the owner's own opencode server, agent general, with its knowledge base and its tools.
No model from outside leads the conversation, because then the own agent would be a tool that is occasionally called.
A fast speech model may later answer small talk and hands over the moment knowledge is needed; it never becomes the record of a conversation.
An answer may take thirty seconds; the channel says so and keeps talking, instead of hiding the wait.

### The channel knows where it is

Every session carries a channel card: which device, which inputs are released, which outputs exist, what the person is doing.
The card is chosen when a session starts or resumes, not guessed from sensors.
The form follows the card: two sentences while driving, a table on the screen at the desk.
The screen in the car is used where it helps, parked included; a channel that cannot show something does not pretend it can.
Gestures are part of the first version wherever a camera is available.

### Speech: local first

Speech recognition and speech output run on the server as long as the quality carries.
When recognition fails, above all on the narrowband microphone in the car, a cloud service may step in, chosen for low cost.
The same holds for the output: a cloud voice is allowed while the bill stays small.
The owner sets a spending ceiling for cloud recognition and cloud voice in the settings.
When the ceiling is reached, the channel downgrades to the fallback model chosen in the settings, by default the free models.
What the fallback costs is not counted; a paid fallback is the owner's own decision.
Locality is the means, not the goal; the goal is a sentence understood at a price that needs no monthly decision.

### Sessions are the subject

The app lists, creates, resumes and deletes the same sessions that exist in the terminal.
One session is one conversation; devices are interchangeable views of it.
Nothing is stored twice: the session is the record, the channel card is a note beside it.
Approvals run without a confirmation prompt, because nobody taps a screen while driving; a pending approval may appear as a page on the car display.

### One codebase

Android comes first, phone and car together, because the car has the hardest rules.
Every surface shares one codebase: the desktop and later iOS reuse the session, the card and the connection, they do not fork them.
A second implementation for a single platform is refused, even when it would be quicker that evening.

### Knowledge travels with the code

Project knowledge lives in this repository as Markdown, with a small search in front of it.
It travels with the code, so a copy on another machine starts informed.
The same knowledge is what lets outside tools such as Matt Pocock's grill-me-with-docs work correctly.
The project speaks English: code, documentation and this text.
Personal data and credentials never enter the repository.

### Scope

It is not an Alexa skill and not an Amazon integration; an Echo at most reads out an announcement.
It is not a telephone service: no number to call, no channel without an app.
It is not a realtime assistant that chats without the knowledge base.
It is not an account service: another person runs it on their own server.
It is meant to become a product that other people use.
It does not replace the terminal or the editor; it is a way in.
It does not check who is speaking; speaker recognition is out of scope, because without reliability it only adds problems.
It does not answer from a cache; every question goes to the agent and gets thought through again, because what is wanted is new thinking, not a stored reply.
Notifications come before unprompted speech: the agent may announce, and may speak on its own only later.

A change aligns when it makes an existing session reachable from another place, keeps the agent as the answerer, and reuses the one codebase.
A change should be resisted when it puts a second brain in front of the agent, adds a second implementation of the same surface, sends audio to a service without a measured gain, checks who is talking before a command counts, or answers a question from a cache instead of from the agent.
