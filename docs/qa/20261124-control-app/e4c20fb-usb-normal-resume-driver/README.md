# USB normal-resume driver — independent source review clear

Independent source/test-report review found **no concrete blocker** in
[`run_normal_resume.py`](driver/run_normal_resume.py), SHA256
`b38a8f00d6e649312cae6ee6392a6c33f776894ccd3b1a08ecca9a809e2cb443`.
This is a source SHA, not a Git revision. [Review details](independent-review.json)
record the checked boundaries and limitations. No tests, network calls or device
operations were performed by this review.

The driver selects the whole `ControlNormalAppResumeTest` class with exactly
eight fixed arguments, **f233 / 2fc8 / e4 / e17**, and the private runner. It imports
the unchanged [f6 engine](../e4c20fb-usb-install-01/helper/usb_stage_install.py)
by verified bytes. Transport-instance selection, binary output and exit-plus-EOF
draining remain in that engine. A module-local hook rechecks admission bytes and
expiry after final transport selection, immediately before the service request.
The durable unknown receipt precedes dispatch; partial output and failures remain
without retries. Shell exit0 is explicitly not JUnit or runtime acceptance.

The retained [14-test report](driver/runtime-driver-tests-02.log) passes in
**0.242s**, exit **0**. Its log SHA256 is
`593a1b951b51586e5df00fff4d892fdd38a463e09b98c8a953a72671372191af`;
[test source](driver/test_run_normal_resume.py) SHA256 is
`53f688df3e1053ef271bc117cd0583793f5c172164323f9e336658b28cd74fee`.
Device boundaries were mocked in those author-run tests. The earlier test log
and [original review-harness failure](driver/runtime-source-review-01.json) are
preserved. Nine runtime-manifest entries and eleven source-review bindings were
independently rehashed; no suite was rerun.

Root still supplies actual normal-UI, notification, fixture and exact owned-task
**37023** closure evidence. The driver retains and hashes that nonempty closure
JSON; it does not interpret it as an automated closure proof. The
[saved description](driver/runtime-description.pending.json) remains held, with
`allowed:false`. After a root-authorized run, root must review the complete JUnit
result, normal-resume phases, owned-display release and external focus/IME/
production reconciliation. No runtime acceptance is recorded here.

The [author's instructions and retained source research](driver/RUNTIME_DRIVER.md)
are archived unchanged, including the separately described task-removal route;
the driver itself never removes a task. Supply `--engine` with the already
archived f6 file's absolute path. No engine copy, app edit, build, device action,
mutable UI capture, failure removal or relaxed gate is included in this archive.
