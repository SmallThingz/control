# One e4/f233 frame diagnostic

Preparation only: no campaign slot or binding02 is created. The generator uses
the exact e4 wrapper `e362e55762d065c4876ad6047c232b71106f2d5b0302753508f1abb71c361694`
and unchanged adapter `f07dfda6c5a4a8818d23d78dd5f72c4a27df266fef8dfcfcdd7451e4aecdadad`.
The wrapper supplies exact f233/e4/e17 and common-v8 identities. Halley's accepted
offline proof is commit `93551f2`; the two canonical receipt hashes in the
generator were independently rechecked. This does not qualify physical UI/IME.

Use the existing reviewed Averroes driver and these names for Kuhn's handoff:

- Canonical driver/capture namespace: `.tmp/control-frame-correlation-e4`.
- Attempt: `diagnostic-frame-e4-f233-01`.
- Raw transcript: `.tmp/control-frame-correlation-e4/raw/diagnostic-frame-e4-f233-01.txt`.
- Prepared inputs: `inputs-01/{plan,interface,preparation}.json`,
  `inputs-01/{qualification,admission}.pending.json` under that namespace.
- Distinct device output paths: `attempts/diagnostic-frame-e4-f233-01`,
  `outer-01`, `trace-01` under the staged namespace; their parents must exist.

1. Root supplies one saved fixture and its hash, explicit geometry, and exact
   staged helper path. The fixture needs the adapter's existing integer fields
   `content_width_px`, `content_height_px`, `density_dpi`, `rotation`, `display_id`,
   `launch_rect`, and `helper_sha256`. Rotation0 allows `1220x1952@0`; rotations1/3
   allow `1220x1830@1`/`1220x1830@3`; all use464dpi/display0. The reported Homev2
   task8831 rectangle `[0,250,1220,2202]` is a current observation, not a generated
   readiness claim. Root's visual/IME qualification remains pending. No rotation
   detection or fallback occurs here or after admission.

   From the integrated root checkout (output parent must already exist), prepare
   once using actual values for these variables:

   ```sh
   python3 -B docs/qa/20261124-control-app/performance/campaign2-binding/prepare_e4_diagnostic.py \
     --fixture "$fixture" --fixture-sha256 "$fixture_sha256" \
     --geometry "$qualified_geometry" --device-helper-path "$staged_helper" \
     --output-dir /workspace/control/.tmp/control-frame-correlation-e4/inputs-01
   ```

   This makes exactly one candidate `perf-active` interface using the existing
   adapter, with a new nonce and the full unchanged workload. Files are created
   exclusively as0600 in a0700 directory even from umask022. Existing/partial
   output is retained; there is no automatic retry. Paths recorded in the plan
   are preparation locations; pass the actual staged paths and unchanged file
   hashes to the diagnostic driver's CLI. Cloud preparation is unprivileged;
   device staging still requires the original root-owned files/directories.

2. Use `.tmp/control-frame-correlation-e4/diagnostic_driver.py`, SHA256
   `c348dd65927e0647079a52d4ec3875e309fb1456a5271f17a590c6ff9b602e7e`.
   It already pins this exact wrapper, candidate and raw namespace; no additional
   driver copy/rebinding is needed. Root completes a **new** qualification copy with actual
   boot, current UID, and nonempty retained onboarding/geometry/IME evidence;
   status/checks have no true defaults. Complete a separate fresh admission
   copy with actual boot/focus, authorization and the existing at-most60s window.
   The generated plan/interface/fixture hashes and rotation are already joined.
   Keep pending originals; make admission last, immediately before dispatch.

3. Use Averroes's existing `check`, then exactly one `run` CLI with these paths
   and hashes. `check` is file-only; no additional device preflight is prescribed.
   Root owns current window/input conflicts and normal QA inactivity before the
   wrapper; busy/passive video is allowed. Preserve the current task until root
   resolves ownership—this generator closes nothing. Use the unchanged transfer
   allowlist/CLI failure retention and Kuhn's six-input reader contract from
   `control-frame-correlation-minimal/NEXT-CAPTURE.txt`, using this canonical
   namespace. Diagnostic trace/reader outcomes do not consume the12 campaign
   slots, relax strict gates, or establish performance acceptance.

Host validation (from the owned worktree):

```sh
CONTROL_E4_DIAGNOSTIC_DRIVER=/workspace/control/.tmp/control-frame-correlation-e4/diagnostic_driver.py \
  python3 -B -m unittest discover \
  -s docs/qa/20261124-control-app/performance/campaign2-binding \
  -p 'test_prepare_e4_diagnostic.py' -v
```

**7 tests pass**, including all three
geometry CLI outputs consumed by the real adapter/wrapper plan matcher, pending
facts, umask022 output modes, invalid inputs, campaign IDs and overwrite refusal.
The exact reviewed driver rejects every generated pending qualification before
loader/device operations. A separate synthetic negative control advances through
the identity/namespace joins but still fails onboarding; no qualification is
accepted. The previous namespace fails the real driver's raw-path predicate for
all three rotations. Generated originals remain unchanged. The new regression
failed against the old generator, then passed after the one-line namespace fix;
logs remain in `.tmp/e4-diagnostic-namespace-{regression-before,tests}.log`.
When the canonical driver is absent, set the environment path above to run this
integration test; the original six tests remain independent of that checkout.

The initial draft failed five assertions because it applied device UID0 checks
to cloud UID1000 preparation; the separate local preparation correction above
leaves device validation unchanged. Initial result and passing log remain in the
owned worktree's `.tmp/e4-diagnostic-generator-{initial-result.json,tests.log}`.
Existing69 wrapper/binding tests were not repeated; their inputs are unchanged.
