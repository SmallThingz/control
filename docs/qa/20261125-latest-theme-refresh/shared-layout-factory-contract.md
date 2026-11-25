# Request content placement factory — frozen

Call `ReverbRequestWindowPlacement.contentParameters()` at the two existing
FrameLayout child parameter sites. It returns a fresh
`FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
ViewGroup.LayoutParams.WRAP_CONTENT)` on every call. No arguments, state,
margins, gravity, styling, background, theme, window type/flags/token, callback,
attachment or lifecycle behavior is introduced. The existing single unstyled
holder and host lifetime remain unchanged. App owner makes only the two call
substitutions; no suppression/baseline workaround.

Library db2892abaa0568ba314feaa36f6c2c869342e1c7 is a direct ac0a child and changes
only ReverbRequestWindowPlacement.kt (one import and four-line factory including
comment/blank). Published normally on own integration branch; no new upstream
fetch/merge. Existing placement implementation is byte-identical after removing
the additive import/factory.

Control pin 188217e617bdf4c7f0462881a43fb9a6a339bec3 is direct
389b5bdc24e6abcea19fdb788502a1bddd694250 (observed root at task start) and changes
only source.json. Fresh published checkout verified all 1078 inputs, 1077 hashes
unchanged, only the factory source hash changed. No input additions/removals.

No tests, Android compilation, lint, device or build ran in this lane. Combined
compilation/lint remains the app/build owners' verification. All earlier frozen
candidate/evidence files remain retained.
