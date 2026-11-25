# Fresh b13 Java sampling attempt02

Host preparation only. Independent final source/pin review and root's fresh
admission precede device use. No new profiler framework or orchestration wrapper.
The withdrawn OEM-qualification draft is absent. The original AOSP-contract,
OEM-conformance and non-atomic ownership limits remain as documented in v1.

RD files under
`B=/mnt/downloads/dev/ai/control/.worktree/e4c20fb-final-rd/.tmp/usb-qa-e4-20261124`:

- `b13-java-sampling-v5-private-parent.py`, SHA
  `41cf6ca8f01f5b9cd773ebab445f226110cb0bc60dfd64718c15347eae523dd0`.
- `root-b13-sampling-navigation-02.py`, SHA
  `5552d09d052fe99fd1f43ee9ef1355c20caee78393ca485919f850618f3f8edf`.
- `b13-java-binding.pending-02.json`: root creates a separate actual binding;
  device/process/context hashes/remote nonce remain null in the template.

Source differs from reviewed v3/e491 only in the nav02 literal and the file-mode
gate/call sites. Exact 770 is opt-in for status and export. Each such acceptance
rechecks the existing source-pinned directory identity, requiring actual
directory UID2000/mode700 and unchanged inode. File regular type, UID2000,
single link, and export before/after inode/size/hash/AMS checks remain. No chmod
or other normalization. Start, stop, ownership, command streams, unknown-outcome
and EOF checks are unchanged. NUL padding accepts exact terminated QA argv0
followed only by NULs; the entire raw cmdline hash remains exact.

Only three navigation namespace literals change from root's retained953916
script: context `b13-observer06-sampling-fit-02`, Home screenshot directory
`b13-sampling-home-return-view-02`, output `b13-sampling-navigation-02`.
The four inputs, structural guards, 500ms quiet periods and saved screenshots
are identical. Root owns fresh fit/continue/bind03; no duplicate helpers here.

Use root's fresh context/process/device and unique remote directory to populate
the template. `state_dir` is new `B/b13-java-sampling-02`; `context_dir` is new
`B/b13-observer06-sampling-fit-02`. Never reuse historical PID12488 or old
context hashes as admission. The root actual-binding filename is independent
of sampler state02; each phase must load the same immutable binding.

With `SAMPLER`, `BINDING` and reviewed `SOURCE_SHA` set to these exact inputs,
root invokes separate phases, inspecting each actual result:

```sh
python3 -B "$SAMPLER" start --binding "$BINDING" --reviewed-source-sha256 "$SOURCE_SHA" --receipt start-01
python3 -B "$SAMPLER" status --binding "$BINDING" --reviewed-source-sha256 "$SOURCE_SHA" --receipt status-01
```

Proceed only with exact owned AMS settings/process and actual ART header. Root
then invokes existing nav02 with fresh context-hash JSON, x/y and selected Home
PNG hash. Its four-input sequence runs automatically. On known navigation
termination (including nonzero exit), root immediately invokes the exact owned
stop, without intervening archive or analysis. Unknown navigation termination
requires root reconciliation; no automatic retry, restart or guessed completion.

```sh
python3 -B "$SAMPLER" stop --binding "$BINDING" --reviewed-source-sha256 "$SOURCE_SHA" --receipt stop-01
python3 -B "$SAMPLER" export --binding "$BINDING" --reviewed-source-sha256 "$SOURCE_SHA" --receipt export-01
python3 -B "$SAMPLER" validate --binding "$BINDING" --reviewed-source-sha256 "$SOURCE_SHA" --receipt validate-01 --export-receipt "$STATE_DIR/export-01/result.json"
```

`STATE_DIR` is the exact state02 above. No file/duration caps or altered workload;
root retains responsibility for exact task/caller restoration. No native profiler
starts concurrently. Existing user-space ART output does not attribute native
RenderThread work or establish CPU shares/BOOTTIME alignment.

Attempt01 is immutable history: root observed exact owned AMS, mode770 status
hold, owned stop0, no navigation, then exported6721B SHA6629da39...08771f.
Its one actual v49 validation reports complete ART,94 slices/errors[], with no
navigation/performance acceptance. Newton owns the actual diagnostic archive.
The original raw cmdline/status failures remain preserved.

Retained focused controls: v3 seven padding controls passed; v5 nine private-parent
controls passed in0.056s. Original20 and padding7 suites were not rerun. v5
tests also use the actual99-byte padding shape/raw hash. Sockets are forbidden;
no actual device, profiler or processor execution was performed by these tests.
