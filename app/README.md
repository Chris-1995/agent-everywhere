# The app

Status: skeleton in progress. The Gradle project has the three modules below; GitHub
Actions builds a signed debug APK. `docs/operations.md` describes the build, the signing
key and the install path.

## Modules

- `shared` (Kotlin Multiplatform): models, the bridge HTTP client and shared state.
- `app` (Compose Multiplatform): the phone UI.
- `desktop` (Compose Desktop): the notebook UI over the same shared state and client.
- `car` (Android library): `CarAppService`, screens and template builders. It depends on
  `shared`, never on Compose.

Both client modules take colours, type, spacing, radii and icons from the design system
in `design/agent-everywhere/` through `shared/DesignTokens.kt`; see `docs/design.md`.
The app theme is `AgentEverywhereTheme`, and session icons are chosen by the shared
`SessionKind.iconRes()` mapping.

## In the car (Android Auto)

- Category `androidx.car.app.category.MESSAGING`, minimum Car API level 7.
- Session list: a `ListTemplate` with one `ConversationItem` per session; the latest
  messages come from the bridge history endpoint.
- Chat: a `ConversationItem` in a `ListTemplate`; the template shows its loading state while
  the answer is pending and is refreshed with `invalidate()` once it arrives. The host's
  reply affordance delivers the recognised text to `ConversationCallback.onTextReply`.
- Notifications: `MessagingStyle` notifications with a reply `Action` and `RemoteInput` are
  required by the messaging category; both paths call the same shared send function.
- Decisions: `ListTemplate` rows built from the card, answered through the decision
  endpoint.

## Why the car module cannot be shared

Android Auto only allows Google's templates. They are Android and Kotlin; there is no
implementation for other UI toolkits. The car view is therefore its own small interface
against the same HTTP connection.

## Constraints that follow from the decisions

- Android first, desktop after (`docs/decisions.md`, E7)
- Kotlin with Compose Multiplatform (E8)
- install the package directly, no store (E10); the Android Auto launcher needs the Play
  internal testing track or a developer head unit (`docs/operations.md`)
- build on GitHub Actions (E9)
- one source, two renderers: the phone page and the car list render the same card
  (`docs/decisions.md`, #3)

## What the app needs from the bridge

| Call | Purpose |
|---|---|
| `GET /sessions` | list |
| `GET /sessions?history=N` | list with each session's latest N messages in one response (falls back to per-session history on older bridges) |
| `POST /sessions` | new session, title from the first sentence |
| `POST /sessions/<id>/say` | send a sentence and wait for the answer |
| `GET /sessions/<id>/history` | recent messages of a session |
| `GET /sessions/<id>/history/hash` | hash of the session's latest fixed history window for cache comparison |
| `GET /sessions/<id>/history?limit=N&after=<hash>` | `changed`, new hash and only the newer tail after that hash, or a `reset` window when the hash is unknown |
| `POST /sessions/<id>/card` | store a decision card (agent side) |
| `GET /sessions/<id>/card` | read the decision card (gzip on request) |
| `POST /sessions/<id>/decision` | answer a question on the card; `end` closes it |
| `GET /sessions/<id>/channel` | read the channel |
| `POST /sessions/<id>/channel` | set the channel |
| `DELETE /sessions/<id>` | delete the session |
