# Read retained post-terminal F1/9b evidence

This is a new read-only host validator, not an exact diff of the historical root
validator: its original executed command/source was not retained. The historical
f27 root-reconciliation receipt77f6 binds fourteen output check names. The new
reader preserves those names and uses exact f6 `unchanged()` comparison
expressions for device and public-production samples. It binds current e047/fa/a0,
observer9b, driver7db and runtimeprofilef749 before evaluating the retained files.

Only after root reports native terminal and fully closed stdout/EOF, set
`ROOT_CLOSED_SHA` to root's actual canonical stdout SHA256 and use:

```bash
B=/mnt/downloads/dev/ai/control/.worktree/e4c20fb-final-rd/.tmp/usb-qa-e4-20261124
A="$B/active-f1-diagnostic-01"
python3 -B "$B/validate-root-result-f1-ea4f0044.py" \
  --attempt-dir "$A" --driver "$B/run-active-f1-7db40f89.py" \
  --profile "$B/active-f1-profile-f749bb42.json" \
  --closed-stdout-sha256 "$ROOT_CLOSED_SHA" \
  --output "$A/root-reconciliation-f1-reader-01.json"
```

Reader SHA256:
ea4f00448018a8a741621c686d85324187b4b63c7bab6d396a364c27874d1607.
It was statically transferred and independently hash-verified on RD; no actual
attempt was read during preparation. It imports no driver/backend and issues no
device, network, process or build command. Raw data stays on RD. Output must be
a new attempt-local file; neither original raw bytes nor receipts are rewritten.

Successful comparison is point-sample reconciliation and two-test JUnit evidence,
not physical/performance/campaign acceptance. Missing after-observation or a
retained after-held receipt cannot pass. Wrong closed-stream hash, source/profile
identity, duplicate JSON keys or nonfinite JSON hold before report creation.
No expired admission is renewed, no fixture is repaired and no runtime is capped.
Eight explicitly synthetic offline controls passed; their source, command and
raw output are retained in `root-result-controls-01.*`. No actual capture replay
or old analyzer suite was performed.
