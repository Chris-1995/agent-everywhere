# The app

Status: skeleton. The Gradle modules are in place and GitHub Actions is set up to build a
debug APK; see `docs/operations.md` for the build and install path and what is verified.

## What goes in

**Shared (Android and desktop)**

- session list with title, time, channel
- chat view of the selected session
- talk button: hold, speak, release
- channel choice: microphone, camera, output
- connection to the bridge on the Pi over HTTP

**Android only**

- car module with the Android for Cars App Library
- category `androidx.car.app.category.MESSAGING`
- `ConversationItem` per session in a `ListTemplate`
- replies by voice through `RemoteInput`
- notifications in `MessagingStyle` so Android Auto accepts them

## Why the car module cannot be shared

Android Auto only allows Google's templates. They are Android and Kotlin; there is no
implementation for other UI toolkits. The car view is therefore its own small interface
against the same HTTP connection.

## Constraints that follow from the decisions

- Android first, desktop after (`docs/decisions.md`, E7)
- Kotlin with Compose Multiplatform (E8)
- install the package directly, no store (E10)
- build on GitHub Actions (E9)

## What the app needs from the bridge

| Call | Purpose |
|---|---|
| `GET /sessions` | list |
| `POST /sessions` | new session, title from the first sentence |
| `POST /sessions/<id>/say` | send a sentence |
| `GET /sessions/<id>/channel` | read the channel |
| `POST /sessions/<id>/channel` | set the channel |
| `DELETE /sessions/<id>` | delete the session |

The history of a session is still missing. Once it is clear where the answer text lives
(`docs/opencode-api.md`), `GET /sessions/<id>/history` follows.
