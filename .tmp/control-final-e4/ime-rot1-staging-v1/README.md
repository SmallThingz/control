# e4 rotation1 IME staging and fixture example

This is local preparation for root. Root reports the inactive update passed all
sample checks and the normal Home floating launch was submitted at 20:29:36 UTC;
its result and manual fit were pending when this packet was requested.

[staging-map.json](staging-map.json) lists six exact local sources, their hashes
and sizes, proposed phone destinations, installed-package expectations and all
driver arguments. Proposed names are not claims of successful staging or vacant
paths. Root must verify destination ownership/mode/hash and preserve unrelated
files. The private-I/O path reuses the historical staged basename only after a
fresh check. The recovery-helper and floating-JAR basenames are fixed.

[fixture.example.json](fixture.example.json) contains exactly the driver's
fixture fields, bound to f233/e4/e17/bf76 and the pinned floating helper:

- CLI geometry: `1220x1830@1`.
- Content: **1220 x 1830**, density **464 dpi**, rotation **1**, display **0**.
- Logical rectangle: **[1020,80,2240,1910]**.
- `manual_reference_path` and `manual_reference_sha256`: **null**, pending actual
  current manual evidence. Every other fixture value is concrete.

The example is deliberately not runnable. Do not stage it as the final fixture
or replace pending evidence with a placeholder digest. No admission JSON or
manual-approval booleans have been manufactured.

After root verifies the actual e4 normal UI, onboarding state and unused empty
editors, retain its real manual reference as a private direct child of the
established phone staging directory. Populate the final fixture with that exact
path and SHA, then hash the final fixture bytes. The map proposes names for the
reference, final fixture and later admission; it does not create those phone
files or prescribe fake contents.

Before minting the short-lived admission, finish staging and require fresh
absence of all QA tasks. The earlier QA-empty observation preceded the normal
Home launch; it cannot establish emptiness afterward. Close only a task root is
currently entitled to close through normal UI. Preserve externally adjusted or
launcher-origin tasks and hold if any QA task remains; no forced cleanup.

Root then supplies actual explicit approvals and fresh boot, focus, selected
IME, rotation and <=60s admission interval bound to the final fixture hash and
new attempt name. All four approval fields must be independently supported by
actual evidence; pending does not mean true. Recheck installed app/observer
hashes and dynamic UIDs through the unchanged driver. If rotation or geometry
changes, this rot1 example is no longer the current fixture.

`validation.json` records local hash/shape/rectangle checks only. No phone read,
staging, input, instrumentation, trace or build occurred. Driver ad4a6bc and its
22-check packet remain unchanged; this packet does not rerun that suite.
