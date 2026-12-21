# Research: how can the car list all server sessions and let one be picked (#160)

Stand 2026-12-21. Sources: AndroidX Car App Library 1.7.0 sources/AAR, developer.android.com
template guides, the repo's car and shared code, `bridge.py`, and the cached E2E run.

## What the car currently does

- `SessionsScreen.reload()` calls `sessionsWithMessages(limit = 10, historyLimit = 5)`
  -> `GET /sessions?limit=10&history=5`. The phone uses the same `SESSION_LIMIT = 10`
  and `HISTORY_LIMIT = 5`.
- `buildSessionListTemplate` builds one `ListTemplate.setSingleList(...)` with: offline
  status `Row`s (0, 1 or 2), optional error rows, a `New session` `Row`, then one
  `ConversationItem` per session.
- Each `ConversationItem` carries the session icon, up to five preview messages, a
  `ConversationCallback` and a `Delete` action. On the head unit the host adds its own
  `Reply` and `Play aloud` buttons next to `Delete`, making every session card tall.
- The app never queries `ConstraintManager` and uses no `SearchTemplate`,
  `SectionedItemTemplate`, `GridTemplate`, `TabTemplate` or `PaneTemplate`.
- Manifest: `minCarApiLevel = 7`, category `MESSAGING`, dependency
  `androidx.car.app:app:1.7.0`.

## How many rows a ListTemplate can hold, and scrolling

- Library cap `ListTemplate.MAX_ALLOWED_ITEMS = 100` (binder guard). `build()` truncates:
  plain `Row`/`GridItem` costs 1 slot, a `ConversationItem` costs 1 + one per message,
  each `ConversationItem` is capped at 10 messages, items are dropped once 100 slots are
  used. Library constraints do not impose a total row count otherwise.
- Host cap: `ConstraintManager.getContentLimit(CONTENT_LIMIT_TYPE_LIST)`. Library
  fallback `content_limit_list` is **6** (grid 6, pane 4, place list 6, route list 3);
  hosts may allow more. The design guide says the List template is vertically scrolling,
  the item limit is **not less than 6** and may be higher in some vehicles, apps must
  query `ConstraintManager`.
- `ListTemplate.Builder` javadoc: the list must be `<= CONTENT_LIMIT_TYPE_LIST` and
  **"The host will ignore any items over that limit."** Same wording for
  `SearchTemplate.setItemList`, `GridTemplate`, `PaneTemplate`. Older library versions
  threw above 6 rows; 1.7.0 silently lets the host ignore excess rows.
- Scrolling: the host renders the accepted items as a scrollable list and scrolls only
  within them. It does not ask the app for more rows at the end and does not throw on
  longer lists. There is no reliable host callback while a `ListTemplate` scrolls.
- Pinned 720p DHU (Android Auto 18.2.6646, `default_720p.ini`, 1280x720): the cached E2E
  screenshot with the 3-session fake bridge shows exactly 6 items (2 status rows,
  `New session`, 3 sessions). Plain rows take ~55-60 px; `ConversationItem` cards with
  `Play aloud`/`Reply`/`Delete` take ~165 px, so only two full cards and the top of a
  third are visible at once. Whether the host cap is 6 is **unverified** (the template
  had exactly 6 items anyway); log `getContentLimit` in the E2E.
- Consequences if the cap is 6: connected `New session` + 5 sessions reachable, sessions
  6-10 from `limit=10` ignored; offline with 2 status rows only 3 sessions reachable.
  A `More` row past the cap is ignored; it must occupy a visible slot or be a header/FAB
  action. Compact `Row`s fit ~6 on 720p but lose preview messages and the host reply
  affordance.

## Template alternatives

| Template | Fit for session overview/selection | Constraints |
|---|---|---|
| `ListTemplate` (current) | Best for a short local list; supports selectable `ItemList`, rows or `ConversationItem`s. | Host content limit (default 6); items over the cap ignored. Refresh only when loading->loaded or same title/structure/toggle change. Header end actions are icon actions; `ActionStrip` up to 2 actions with at most 1 titled (deprecated for `Header`). |
| `SearchTemplate` | **Best fit for an `Add Existing`/server-session picker.** Search bar supports typing while parked and speech while driving; `SearchCallback.onSearchTextChanged`/`onSearchSubmitted`. | Results use `CONTENT_LIMIT_TYPE_LIST`, items over the cap ignored. The list cannot be selectable, so results need clickable `Row`s (ConversationItem has no click listener). Rows max 2 text lines, no toggle. **Any content change counts as a refresh**, so updating results as the user types does not consume template quota. Host may batch `onSearchTextChanged`. |
| `SectionedItemTemplate` | Can mix `RowSection`/`GridSection` with headers, e.g. `New`, `My sessions`, `Server sessions`. | `@ExperimentalCarApi` in 1.7.0, only `RowSection`/`GridSection`; API 8 host (`minCarApiLevel` is 7 today, check API level at runtime). Host cap unverified. 1.7.0 only supports boolean alphabetical indexing. |
| `GridTemplate` | Compact tile overview (`GridItem` icon/text/badge/click). Could show `New` + 5 sessions. | Content limit `CONTENT_LIMIT_TYPE_GRID`, default 6. No preview messages, short text, status in header. |
| `PaneTemplate` | Not suitable for choosing; pane rows cannot have click/toggle; 2 pane actions. | Content limit default 4. Informational only. |
| `TabTemplate` | Container for 2-4 tabs, each embedding ListTemplate, GridTemplate, SearchTemplate, PaneTemplate, MessageTemplate (SectionedItem from API 8). Could separate `Sessions` and `Add existing`. | Car API 6, requires app-icon header action. Does not raise the per-list limit; embedded headers/action strips ignored. |

No single template shows all server sessions: every list/grid template is subject to the
host content limit. Workable patterns:

1. Local list (after #136): `ListTemplate` with only the device-local sessions and
   `Add Existing` as a row/header/FAB; compact `Row`s instead of `ConversationItem`s if
   more than 2-3 sessions must be visible.
2. `Add Existing` picker: `SearchTemplate` over server sessions, with client- or
   bridge-side filtering; paging if results exceed the host limit.
3. Optional organisation: `TabTemplate` ("My sessions"/"Add existing") or
   `SectionedItemTemplate` (API 8); neither removes the row cap.

## Paging, refresh while scrolling, ActionStrip

- The official Car App sample `PagedListTemplate` reads `getContentLimit`, slices a page,
  adds a `More` header action and caps `MAX_PAGES = 2`.
- Paging a `ListTemplate` changes rows/titles, which does not qualify as refresh and
  counts against the **5-template task quota**. `ConstraintManager.isAppDrivenRefreshEnabled()`
  (API 6) tells whether refresh is supported without a step (unverified on AA 18.2).
  `SearchTemplate` is the exception: any content change is a refresh.
- `OnContentRefreshListener`/`Delegate` (API 5) exist in 1.7.0 only on
  `PlaceListMapTemplate` and `PlaceListNavigationTemplate`, not on `ListTemplate`. There is
  no `Action.TYPE_REFRESH`. `ActionStrip` is a plain action list; `ListTemplate.setActionStrip`
  is deprecated for header end actions.
- Lists do not refresh while scrolling. A list stays a static snapshot until the app
  calls `invalidate()`; scroll changes in the host do not notify the app through any
  supported `ListTemplate` API. `ItemList.setOnItemsVisibilityChangedListener` exists
  since 1.0 but `addSectionedList` rejects it; single-list behavior is unverified and not
  a reliable infinite-scroll hook.

## Is `limit=10` a host limit? What `/sessions` supports

- No, `limit=10` is an app choice: car hard-codes it (`SessionsScreen.kt`), shared client
  default is 20, bridge default is 20.
- Bridge `GET /sessions?limit=N&history=K`: fetches the full opencode session list, sorts
  by `time.updated` descending, slices `raw[:limit]`, derives titles/kinds, optionally
  adds the latest K messages. Items carry `id`, `title`, `agent`, `kind`, `updated`,
  `channel`, optional `messages`.
- It has **no offset/cursor, no total/has_more and no search query**; `limit` is not
  clamped. For `Add Existing` over many sessions either request a large limit and filter
  client-side, or add bridge parameters (`offset`/`after`, `q`, `total`/`has_more`) or a
  search endpoint. `GET /sessions/<id>` does not exist.
- Bridge returns newest first; `POST /sessions` creates; `DELETE /sessions/<id>` deletes
  server-side, which #145 replaces with local removal.

## What Add Existing parity (#145) needs on Android Auto

#145: the car list uses the same device-local store as the phone, an `Add Existing`
entry lists server sessions and adds one, local removal instead of server deletion, and
the template row/text limits and task-flow rules are respected. #136 defines the shared
behaviour: persist local session IDs per device, auto-add on open/create/Add Existing,
start empty on fresh install showing `New Session` and `Add Existing`, cache
title/preview/time, never delete server sessions. None of that local-store code exists
yet; the car still calls `client.deleteSession(...)` and auto-creates on an empty
successful load.

On Android Auto:

1. Local session list is the main `ListTemplate`, likely compact `Row`s rather than
   `ConversationItem`s so ~6 rows give an overview on 720p. `New session` and
   `Add Existing` should be header actions/FABs if possible, because each in-list row
   consumes a host slot (status rows already take up to two).
2. `Add Existing` screen should use `SearchTemplate`: voice while driving, keyboard when
   parked, result updates are free refreshes. Results must be clickable `Row`s (search
   list cannot be selectable), showing title/kind/updated; selecting one adds it to the
   local store and opens it in one step. `setLoading(true)` for searches over ~1 second.
3. Server volume: bridge has no search/paging. Either fetch a larger limit and filter
   client-side, or extend the bridge with query/offset/has_more. With the host cap ~6, a
   search box is the practical way to reach sessions outside the first few; a paged
   `ListTemplate` works but respects the 5-template quota.
4. Remove: reuse the confirmation pattern but call local removal instead of
   `DELETE /sessions/<id>`; drop the server-delete dialog copy.
5. API choices: `TabTemplate` (API 6) can host "Sessions"/"Add existing" tabs but does
   not raise the row cap. `SectionedItemTemplate` is experimental in 1.7.0 and needs
   API 8. `GridTemplate` shows ~6 compact tiles without previews. `PaneTemplate` cannot
   select.
6. E2E: the driver only checks `GET /sessions?limit=10&history=5` against a 3-session
   fake bridge. For #145 it needs a fake bridge with >6 sessions, a logged `getContentLimit`
   value and assertions for `Add Existing`, paging/search, local removal and row counts.

## Unverified / worth measuring

- Exact `ConstraintManager.getContentLimit(CONTENT_LIMIT_TYPE_LIST/GRID/PANE)` values on
  Android Auto 18.2.6646 on the 720p DHU; the E2E does not log them.
- Whether Android Auto invokes `ItemList.OnItemVisibilityChangedListener` for a
  single-list `ListTemplate`.
- Whether `ConstraintManager.isAppDrivenRefreshEnabled()` is true on AA 18.2.
- Runtime support and item cap of `SectionedItemTemplate` on AA 18.2.
