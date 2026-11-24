# Final 107 manual checkpoints through 19:24 UTC

**Persisted onboarding completion is observed; an owned full onboarding flow
and unobscured physical fit are not established.** This is a coordinator-attributed
checkpoint, separate from the archived [two CM headless regression passes and
QA update](../final-107-update-headless/README.md). No raw manual command/window/
lease/preference transcript or image bytes were supplied for this addendum.
The archivist made no phone query, viewed no screenshot and read no preference.

The [reported observations](operator-observations.json) retain the following
sequence without attributing external actions to root:

| Checkpoint, 2026-11-24 UTC | Observation | Limit |
| --- | --- | --- |
| Earlier manual view | Task **8821**, UID **10716**, PID **10866**, freeform **1220 × 1952**, density **464**, rotation **0**; three permission rows and small Continue | PiP overlaps Notifications; QA unfocused. Improved appearance is not unobscured fit/full flow |
| First focus attempt | Lease expired at the first assertion before input | No tap; no root-owned Continue |
| **19:16:27** | Same task/UID/PID externally shrunk and moved right, now Connection setup | Actor/cause unknown. Empty input-window result came from a wrong-line-format filter, not verified absence |
| **19:21–22** | Same task/UID/PID externally **fullscreen**, task size **2**, second PhoneActivity ActivityRecord **4707370**; Settings/integration descriptions visible | Unrelated floating dictation overlap; QA unfocused; selected UI snapshot exposes only `ScrollArea` |
| **19:24:04** | Exact QA `shared_prefs/rc.onboarding.xml` boolean **`complete=true`** | Only that boolean read; no other preferences/credentials. Persisted state does not establish who completed onboarding or which UI path ran |

Root reports **no QA input**, no Continue/Set up later/Home action and no
ownership of the resulting transition. At 19:24:04, `recording_empty=false`,
IME is hidden and an unrelated app has foreground focus. Root preserves the
user-adjusted window and defers input during actual voice use; no restore,
resize, cleanup or extra input action is authorized by this archive.

The 19:22 phone-only screenshot is
`final-107-visible-onboarding-v1/current-192220.png`, SHA-256
**`cc76e3d70559644ba3b41fa2e3344395439b1f268d21a0885e4691445c45716f`**.
The earlier 19:16:27 image hash is
`2ed55a108c155d437e1f462aa9c2634e5eefb0c9cdfbfce7e5fe3cdccadb46f6`.
These hashes are coordinator-supplied bindings, not independent image rehashes.
Both images remain phone-only; unrelated user content is not exported. The
initial improved-image report supplies only prefix `d4b3a…`, not a full hash.

Physical fit, actual IME input, performance, active recovery and production
readiness remain pending. The headless test package's two passes remain a real,
bounded ART result; they do not certify these manual actions. Old
[439 fresh-onboarding failures](../final-673-new-install-onboarding/README.md)
and the [earlier manual checkpoint](../final-107-update-headless/manual-ui-checkpoint.json)
remain unchanged. UID/task observations are historical sample identities, not
hardcoded guards for future operations.

[Manifest](manifest.json) binds this narrative and the attributed structured
account. No screenshot, APK, credential, raw other-app metadata or additional
preference data is included; no test/build/hash sweep was repeated.
