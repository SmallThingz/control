# Private observer USB profile — static archive and reported read-only pass

Root reports the exact **91e84342** profile's actual `check` exited **0** with
`readonly_compatible`: target **f233 / UID11519** public identity equal,
private observer absent, and production public samples equal. The
[status record](root-readonly-status.json) preserves that report. Its raw function
summary and actual host `check.final.json` are **pending root capture**; this
archive does not invent their path, hash or unreported checks.

Observer **stage and install have not occurred** at this checkpoint. Root is
waiting for the independent Email visual-test owner's USB turn to finish.
No private instrumentation, UI qualification or runtime acceptance is recorded.

The frozen [138-line profile](helper/usb_private_observer.py) has SHA256
`91e84342ef83a7318d4862ef57f155e01fbba0583d364e26dea850c948a715ac`.
It reuses the already archived [installer engine](../e4c20fb-usb-install-01/helper/usb_stage_install.py),
SHA256 `f6f85f45fe94c493c2634990c8f60b4331051532acd99c1421e4c8607eb542e6`,
without changing or duplicating it. When running the archived profile, supply
`--engine` with that exact engine's absolute path; the retained test harness's
original working-directory layout is documented by its source and usage.

The fixed observer is **2fc8d4c9…**, **832,289 bytes**, package
`app.smallthingz.control.uiqa.cloud.test`. The [signed audit](../private-observer-e4c20fb/signed-observer-audit.json)
and [manifest](../private-observer-e4c20fb/manifest.txt) declare
`ControlPrivateDisplayRunner`, targeting `app.smallthingz.control.uiqa.cloud`,
with **testOnly=false**. The sole install command therefore uses **`-R --user 0`**,
with neither `-t` nor `-g`. Target **f233 / 34,564,441 bytes / UID11519** is verified
independently before sampling completes, immediately before dispatch, and after;
installed instrumentation must match the exact private runner and target.
The profile uses a new phone directory and separately bound host state.

[Nine focused offline tests](helper/private-profile-tests-01.log) passed in
**0.137s**, exit **0**. [Test source](helper/test_usb_private_observer.py) and the
[original validation receipt](helper/private-profile-validation.json) are preserved
byte-for-byte; no tests were rerun for this archive. Boole's subsequent
[source-review closeout](peer-closeout.json) is **clear**. Earlier “review requested”
and “check pending” text in the original [usage](helper/PRIVATE-OBSERVER-USAGE.txt)
and validation files remains historical preparation evidence.

[Manifest](manifest.json) and [verification](verification.json) bind this static
packet. No APK copy, engine edit, mutable UI evidence, device operation, source
freeze change, failure removal or acceptance-gate change is part of this commit.
