# Research: rich Markdown rendering for chat responses in Compose Multiplatform

Ticket: #126. Branch: `research-markdown-rendering`. Checked on 2026-12-21 against the
repository and the published library metadata on Maven Central.

## Current state

- `shared/.../PlainText.kt` (`markdownToPlainText`) strips Markdown to plain text: links
  keep only their label, tables become pipe text, headings/lists lose markers.
- `phoneChatMessages()` in `PhoneChat.kt` applies `markdownToPlainText` to every message
  before `AeChatScreen` sees it; `AeMessageRow` renders `Text(message.text)`.
- Session list previews and notifications want plain text (`singleLinePreview` /
  `latestMessagePreview`), so `markdownToPlainText` must stay for those surfaces.

Toolchain in the repo: Kotlin 2.1.0, Compose Multiplatform 1.7.3, Android compileSdk 36,
minSdk 26, JVM toolchain 17, shared UI in `jvmCommonMain` (Android + Desktop).

## Options compared

| Option | Fit for this repo | Tables / links / code | Streaming | Notes |
|---|---|---|---|---|
| `com.mikepenz:multiplatform-markdown-renderer` + `-m3` 0.30.0 | Kotlin 2.1.0, Android + Desktop commonMain; Apache 2.0 | GFM tables since 0.28/0.30; links via `LocalUriHandler`; fenced code; headings, lists, quotes, inline styles | No streaming state in 0.30.0; re-parse full text on each update | Table cells are `maxLines = 1` + ellipsis in 0.30.0; every element overridable via `MarkdownComponents`; Material3 defaults + `markdownColor()` / `markdownTypography()` |
| Same library 0.42.0+ | Needs newer toolchain: 0.47 migration notes Kotlin 2.5.0 / Compose 1.13; 0.42 added `StreamingMarkdownState` | Same, newer table fixes | `rememberStreamingMarkdownState()` | Best long-term if the toolchain is upgraded |
| `com.halilibo.compose-richtext` 1.0.0-alpha02 | Compose 1.7.1, Kotlin 2.0.21; Android + Desktop; Apache 2.0 | CommonMark + GFM tables via commonmark-java; links | no streaming API | Alpha, "no tests and some things might be broken"; API may change |
| `feiyin0719/ComposeMarkdownMultiplatform` 0.3.0 | Kotlin 2.0.21+, Android/Desktop; table plugin; streaming parsing | CommonMark + table plugin | streaming parsing | Less mainstream; small ecosystem |
| `adamglin0/compose-markdown` 2.1.0 | Built against Compose 1.12.1, compileSdk 37, Java 21 | CommonMark/GFM tables, streaming | append-only streaming | Not compatible with current toolchain |
| `huarangmeng/Markdown` 1.6.3 | Kotlin 2.4.0, Compose 1.11.1, compileSdk 36 | Very broad GFM + extensions | streaming | Not compatible with Kotlin 2.1.0 |
| Custom renderer on `org.jetbrains:markdown` | Already a transitive dep of the mikepenz option | Full control | Can be built append-only | Most work: tables, links, code, inline spans, tests |

## Recommendation

Use `com.mikepenz:multiplatform-markdown-renderer` and `-m3` **0.30.0** now:

```kotlin
// shared/build.gradle.kts, jvmCommonMain dependencies
implementation("com.mikepenz:multiplatform-markdown-renderer:0.30.0")
implementation("com.mikepenz:multiplatform-markdown-renderer-m3:0.30.0")
```

Why 0.30.0: it is the release line built for Kotlin 2.1.0 and the Compose 1.7/1.8
generation, supports GFM tables, links, code blocks and headings, and exposes
`MarkdownComponents` so tables/code blocks can be styled with Agent Everywhere tokens
(`AeTheme.colors`, `AeTheme.type`, `DesignTokens`). The `-m3` module gives Material 3
defaults; `markdownColor()`, `markdownTypography()` and `markdownDimens()` override them.

Implementation notes:

1. Stop stripping Markdown in `phoneChatMessages()` for chat rendering. Keep raw message
   text in `PhoneChatUi.messages` (or add a raw field) and render it with
   `Markdown(message.text, ...)` in `AeMessageRow`. Keep `markdownToPlainText` for session
   list previews and notifications.
2. Links: the library uses `LocalUriHandler.current`; on Android/Desktop that opens the
   system browser. If links should open in the existing in-app WebView overlay, wire a
   custom link component/callback instead.
3. Tables: 0.30.0 renders cells with `maxLines = 1` + ellipsis and horizontal scroll for
   wide tables. If long cell text must wrap, replace the `table` component in
   `MarkdownComponents` with a custom table layout; the AST node is available.
4. Code blocks: monospace with a background from the design tokens; a copy button can be
   added via the code component.
5. Streaming partial answers: 0.30.0 has no `StreamingMarkdownState`; it parses the full
   string on composition. For chat-length answers this is acceptable. If streaming
   performance becomes a problem, upgrade the toolchain to Kotlin 2.4+/Compose 1.12+ and
   move to 0.42+ with `rememberStreamingMarkdownState()`.
6. HTML: raw HTML is not rendered; the app's chat text does not rely on it.

## Files to change when built

- `shared/build.gradle.kts` (`jvmCommonMain` dependencies).
- `shared/src/jvmCommonMain/.../ui/AeChatScreen.kt` (`AeMessageRow`).
- `shared/src/commonMain/.../PhoneChat.kt` (`phoneChatMessages` / `PhoneChatUi`).
- Tests for raw-vs-preview text and Markdown rendering state.

## Sources

- `mikepenz/multiplatform-markdown-renderer` README and MIGRATION.md (table support
  since 0.30, streaming state in 0.42, toolchain requirements for 0.47).
- Maven Central metadata for `multiplatform-markdown-renderer` / `-m3` 0.30.0:
  `kotlin-stdlib 2.1.0`, `org.jetbrains:markdown 0.7.3`; source jar shows
  `MarkdownTable.kt`, `LocalUriHandler`, `MarkdownComponents`.
- `compose-richtext` docs and Maven POM (1.0.0-alpha02: Compose 1.7.1, Kotlin 2.0.21).
- `adamglin0/compose-markdown` README (Compose 1.12.1, compileSdk 37, Java 21).
- `huarangmeng/Markdown` README (1.6.3: Kotlin 2.4.0, Compose 1.11.1, compileSdk 36).
- `feiyin0719/ComposeMarkdownMultiplatform` README (Kotlin 2.0.21+, table plugin).
- Repository: `PlainText.kt`, `PhoneChat.kt`, `AeChatScreen.kt`, `build.gradle.kts`.
