# Conditional external navigation arm — root runbook

This packet implements normal input and evidence capture only. Root's actual
903/06 strict result failed all three p95 budgets, justifying this separate
diagnostic. It is not an installation, launch, trace
controller or qualification pass. Existing86fb, APKs, observer, gates and original
failures are unchanged. No device call was made while preparing this packet.

## Inputs after the capability check

The minimal read-only producer query is `/system/bin/perfetto --query` through
root's existing exact USB smart-socket transport. See CAPABILITY.md for the
required sources, preserved output and the limits of this query.

Use the same policy for both arms. Baseline is exact eae/058abc/2ad480; candidate
is exact903/bd555/a0. Pending JSON files are deliberately rejected. Fill a NEW
private profile from an actual normal launch, after fit/onboarding and empty
Settings are established for that arm. Do not copy task37219 or any completed
instrumentation/fit task into a new admission. No baseline data/UID/fit fallback.

The root-owned caller is host Python over the existing pinned USB transport;
the phone command caller stays shell UID2000/user0/API36, with its actually read
SELinux context. Exact serial is MZONCYTO5DW8Y9S8 / USB3-2; transport ID is fresh.
Observed process PID/start ticks/UID, getconf CLK_TCK, boot ID, Activity/task/window,
geometry and two root-reviewed screenshots are required. All are checked at
dispatch. The app APK is independently hashed during every guard. The full
input-window order is checked for visible overlap; unknown formats hold.

Capabilities to establish once before filling inputs: exact device process
stat/status and tick rate readable by shell; known input/window dump format;
opaque noninterlaced 8-bit RGB/RGBA screenshot with a stable full content crop;
distinct Home and empty Settings reference pixels; actual header Settings/back
tap locations; FrameTimeline producers/schema/clock and window-to-layer ownership
evidence required by Pascal's separate reader. No fallback, privileged read,
accessibility dump, stale coordinate, fake fit or synthetic credential is supplied.

Each image must be an actual full screenshot in a private0700 directory, regular
single-link0400/0600 file; profile binds its exact SHA. Pixels inside
[40,300,1040,1900] are compared exactly. Fill screenshot_size from the actual PNG.
Unsupported PNG/dynamic pixels cause a retained hold, not a threshold or cropped
mask invented after the result. Check image stability/cost during capability
qualification, outside the measured attempt. No new image library is needed.

Choose and bind `dispatch_max_age_ms` from that capability observation, same for
both arms, positive and at most60000. It bounds a fresh per-action observation,
not the workload duration. First dispatch also has the independent60s root-start
admission. No elapsed workload cap or retry exists. The250ms sleep is only after
each return Home and follows the old return-settling policy.

Keep the source directory private and stage the four runtime `.py` files together:
controller.py, usb_backend.py, guards.py, visual.py. Source/module SHA pins below
and SHA256SUMS are checked before device dispatch. Existing engine/reader sources
remain separate and unchanged:

```
ENGINE=B/usb-stage-install-f6f85f45.py
READER=B/launch-floating-usb-6ef7fbb5.py
B=/mnt/downloads/dev/ai/control/.worktree/e4c20fb-final-rd/.tmp/usb-qa-e4-20261124
```

Engine SHA f6f85f45fe94c493c2634990c8f60b4331051532acd99c1421e4c8607eb542e6;
reader SHA6ef7fbb57aef5e5f12dca093005f137ab4c248c79f94f6c5227021c8c8e1dc71.
The old engine installer and old reader launch entry points are NEVER called.
Only their pinned transport/metadata functions are used. The backend's companion
hash literals bind guards.py and visual.py; no ambient Python module import.

## CLI and capture coordination

Let ROOT_PACKET be the staged source directory and ROOT_PRIVATE an existing
owned0700 `.tmp` directory. Create profile.json from one pending profile with all
actual values; compute its SHA. The external capture owner starts a separately
declared full-span capture and supplies capture-ready.json using
capture-ready.pending.json's exact schema, profile SHA, same boot, clock6,
config SHA, `max_file_size_bytes:null`, the actual positive `buffer_bytes`, and
`max_duration_ms:null`. A 16MiB buffer allocation is allowed; it is not a file
ceiling. The root-owned config streams the full span without `max_file_size_bytes`
or duration aborts, through natural controller completion or an explicit owned
stop after failure. This is an upstream assertion; Pascal's completed-capture
v2 receipt and reader independently check actual coverage, flush, loss and
truncation. A full buffer, storage error or truncated trace is retained as
incomplete, never repaired by dropping rows or automatically rerunning.

Create a fresh admission.json bound to both profile and capture-ready SHA, actual
60s-or-shorter start interval, new attempt ID and true qualification assertions
only after they are established. Profiles/admission/capture files are0600.

The concrete command has no caller-supplied device command or executable:

```sh
python3 -B "$ROOT_PACKET/controller.py" check \
  --profile "$ROOT_PRIVATE/profile.json" --profile-sha256 "$ROOT_PROFILE_SHA" \
  --admission "$ROOT_PRIVATE/admission.json" --admission-sha256 "$ROOT_ADMISSION_SHA" \
  --capture-ready "$ROOT_PRIVATE/capture-ready.json" \
  --controller-sha256 "$ROOT_CONTROLLER_SHA" \
  --backend "$ROOT_PACKET/usb_backend.py" --backend-sha256 "$ROOT_BACKEND_SHA" \
  --engine "$ENGINE" --reader "$READER"
```

`check` reads/verifies inputs and decodes the two reference PNGs on host only;
it opens no socket. It does not supply physical admission. For the actual arm,
use the same argv with `run` instead of `check` and add
`--output "$ROOT_PRIVATE/ATTEMPT_ID"`, matching profile.attempt_id. The output
directory must not exist. Start while admission is fresh; expiry holds, never
auto-renews. Capture starts before block_start and stops after natural completion
or a retained failure; the controller never starts/stops it or changes policy.

On complete, the exit code is0 and status complete means exactly200 normal taps
acknowledged AND200 destination matches plus100 return settles. It does NOT mean
performance acceptance. Exit2 is a held prefix, exit3 an unknown outcome. Never
rerun against an existing attempt directory or replay the last input. On partial
transport evidence do not dispatch compensating actions. Root reconciles it.

## Evidence and storage

manifest.json / ledger.jsonl / result.json follow CONTRACT.md. Intent is durable
before each possible input. Dispatch has null boottime deliberately: it is a
write-ahead journal, not proof of submission. Known drained exit is separate
from destination visual state. Device uptime precision is retained as interval;
host monotonic is freshness only. block_end uses its actual final clock sample;
the whole span is retained in detail.whole_block_boottime. All pending, failed,
unknown and partial records remain. A missing/partial final file is incomplete.

Raw stdout/stderr and handshake/shell framing are retained per command. Partial
payload chunks are written before another recv, including when EOF arrives before
the declared length. Exact transport inventory, selection, terminal+EOF and
no-packet-after-exit checks remain. The only changed state is normal display0 tap.
No app launch/close, permission operation, root grant, signal or hidden UI work.

There are400 fresh full screenshots plus two references. At historical~2.5MB
per full screenshot this can approach1GB per arm, plus metadata. Keep actual
outputs on RD with adequate space; do not transfer this payload to cloud or delete
old evidence to fit it. All screenshot/guard work stays in the measured span;
host decoding and metadata latency also change input pacing. This is not a
zero-overhead or identical-input counterfactual to the instrumented workload.

## How to use the result

Pascal's external-only reader owns trace/extraction/capture/ownership checks and
the unchanged numerical budget comparisons. This first A→B pair is diagnostic,
with order/load confounding and no CPU confidence claim. A failed/incomplete
trace does not justify excluding late/bad frames or relaunching automatically.

The user's goal is a verified performant production app, not permanent compliance
with our12-slot bookkeeping. Preserve those old outcomes as history. After the
first valid pair, select the smallest additional evidence needed: e.g. a reverse
B→A comparison if order/load plausibly matters, or targeted normal edit/theme
coverage if navigation alone cannot answer the relevant behavior. Do not mandate
12 more slots automatically, waive justified budgets, claim an old pass, or erase
functional/IME/provider/lifecycle/memory obligations. No extra comparison is
executed or authorized automatically by this controller.
