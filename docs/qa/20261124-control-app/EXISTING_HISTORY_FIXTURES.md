# Explicit existing-history browser fixtures

Both exact selections below now have [private-v6 device-pass evidence](private-v6/README.md)
on app `9beca481…` and observer `2deb9da6…`, built from test source `1399105`.
Each passes one test and all six recorded checks; scope and point-sample limits
are preserved in that bundle. The original `offline` and `network` test classes
retain their empty-history requirements unchanged. The prior failed empty-history
attempt remains failed; this is not evidence for later feature changes.

| Mode | Exact whole class |
| --- | --- |
| `offline-existing-history` | `dev.aicore.app.phone.qa.ControlOfflineExistingHistoryFlowTest` |
| `network-existing-history` | `dev.aicore.app.phone.qa.ControlBrowserNetworkExistingHistoryFlowTest` |

Use the existing private runner, `control-normal-app-v1`, and exact eight
arguments documented in [README.md](README.md). No new argument, method filter,
caller-supplied class, fixture-repair switch, or broader window admission is added.
Root must bind the new test APK hash to its build and select the matching mode
and class. All package, display, window, focus and cleanup guards still apply.

## Fixture evidence before invocation

Root binds metadata from the exact QA package to exactly one stored record from
the earlier public example.com test, using count and known-URL matching/hash
without retaining titles or arbitrary browsing contents. This is not authority
to remove unrelated records. The tests themselves do not read preferences,
files, reflection or private app APIs.

The actual browser start page must expose New tab, Recent visits, exactly one
enabled visit action for `https://example.com`, and one All history action. The
helper counts shown actions even below the viewport and then brings the visit
into view and checks its enabled semantics. The title/description is observed
and retained in memory only, never hardcoded or emitted in assertion output.
Missing, extra, disabled or wrong-origin rows fail; there is no empty/nonempty
fallback. Root's stored-URL check remains necessary because the UI displays the
origin rather than the full URL. A raw record that the app does not render does
not satisfy this fixture: the current history reader rejects URLs with query
strings or fragments.

## Assertions and data preservation

The offline selection checks this fixture before changing any Settings drafts.
It retains the provider draft/Undo, request dependency, integration opt-out,
rejected HTTP address, tab count, tab close/restore and Home assertions from the
empty-history flow. At every former empty-history checkpoint, its own strict
assertion requires the same single rendered visit and exact observed semantic
description. It never opens the visit or makes a network request. Missing visits,
an added visit, changed title/origin, or altered tab/address behavior must fail.

The network selection checks the existing visit before the usual explicit
`https://example.com/` navigation and same-document fragment history sequence.
It retains TLS/completion, real renderer history, app Back, engine Forward and
tab restoration checks. The new-tab start page must then contain exactly one
visit matching the actual loaded page title/origin. Revisiting a public page can
update its stored title through normal app behavior; byte-identical preferences
are not a network-test promise. No direct storage write, seeding, deletion,
History menu or Clear history action occurs in either test.

Receipts use `offline_existing_history_*` and `network_existing_history_*`
phases. Require the matching `*_batch_completed`, JUnit success and normal
cleanup; completion of earlier phases is not a full-flow pass. Preserve failed
attempts and record root's fixture binding alongside each new invocation.

These selections do not qualify empty-history rendering, the History popup,
Clear history confirmation, real IME input, TalkBack, or performance. The private
display's routing/point-sample limitations remain unchanged.
