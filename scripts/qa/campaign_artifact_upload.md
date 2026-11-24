# Campaign2 completed-stdout upload helper

`campaign_artifact_upload.py` is a standalone Python 3 standard-library helper
for the root coordinator. It prepares a completed `run_slot` stdout artifact,
sends one explicitly requested PUT, or performs a separately requested GET
reconciliation. It does not start a workload, operate the phone, install an APK,
change a campaign binding, or interpret JUnit/performance acceptance. Importing
the module performs no file or network operation.

This implementation was qualified **offline only** in the existing
`mcp-provider-fixture` worktree. No CM interaction or request to the deployed
relay occurred. Production source `67361ac`, installed QA
`43960d5946cdb8fbf075b6f62ca3d0ebb3fa34d2e2a61f1dce95595416243628`
and observer
`bf76b282748ace5f28b88cd596ad5b751209fe932db77121308736d45a6561cb`
are qualification context, not artifacts built or tested by this helper work.
The existing cloud GET 403, primary-isolation mismatch, original failed runs
and all strict acceptance gates retain their previous status.

## Immutable relay contract

The retained relay source is SHA-256
`13700b95129f1c167af2aa8e600c413edfb511dd152ae47cc9949724cd57aa6d`;
its README is
`f8c09d852826eded417371e1297bc25f6e97179f9741a49fd86ece2e3e6e2be5`.
The helper pins the public origin
`https://marble-yarn-photograph-sorry.trycloudflare.com` and permits only
`/artifacts/control-perf-campaign2-00.txt.gz` through slot `11`.
It never uses the relay's `probe` alias. Slot names must match the existing
ordered campaign's `planned_sequence`; they do not authorize a new attempt.

Authorization is read only during an explicit PUT/GET, from
`/data/local/tmp/control-qa-transfer-auth-20261124`. The file must be a regular,
single-link file owned by UID 0 with exact mode 0600. Symlinks, including ancestor
symlinks, are refused. Its only line must be `Authorization: Bearer ` followed
by the relay's 64 printable ASCII token characters (optional LF or CRLF).
The secret is never put in argv, environment, URLs, journals, receipts or output.
Raw response bodies and exception messages are not persisted or printed.

The helper uses verified TLS and `http.client`, without proxy-environment
handling, redirect following or HTTP retries. `fixedContentLength` in the
dispatch journal is the exact compressed size, at most 67,108,864 bytes; this is
sent as `Content-Length`, with lowercase `X-Content-SHA256` of those same bytes
and `Content-Type: application/gzip`. There is no multipart, chunked body or
HTTP content encoding. A 30-second socket I/O timeout applies to connection,
read and write waits. Writes continue after each successful partial send;
there is no transfer, campaign, test or CPU deadline. DNS resolution is left
to the runtime, with no added overall deadline.

## Root operation (not executed on CM)

Use the existing root Python operator environment and its identity/scope guards.
No Android/app build is required. Record the actual staged script SHA-256 before
root uses it. Host Python 3.12.14 was tested; phone Python/TLS/filesystem behavior
and public upload connectivity remain unqualified.

Set `QA_COMPLETED_RUN` to the absolute, private mode0700 directory produced by
the existing root `run_slot` wrapper. It must contain its original
`run-interface.json`, `orchestration.json` and `stdout.txt`, owned by root,
single-link regular files of mode0600 or 0400. Set `QA_UPLOAD_SPOOL` to one
existing, absolute, root-owned mode0700 directory dedicated to this campaign.
Use that **same spool for every command and every slot**; never switch spools
to evade a reservation. Files and directories must not have concurrent writers.
Use owned `.tmp` storage for host preparation/testing, not `/tmp`.

Preparation verifies a known terminal exit, complete retained stdout, no unread
output or bytes at risk, and the recorded raw byte count/SHA. It accepts a
nonzero exit or failed JUnit result if its stdout is complete: retention must
not hide failures. Unknown or incomplete runs are refused. It checks the slot
and raw path against the original interface, and hashes both original metadata
files without modifying them. Root's existing experiment/admission checks remain
responsible for the actual app, observer, geometry and campaign qualification.

```sh
python3 scripts/qa/campaign_artifact_upload.py prepare \
  --slot 00 --run-directory "$QA_COMPLETED_RUN" --spool "$QA_UPLOAD_SPOOL"
```

Preparation reserves `<spool>/00` exclusively and creates the gzip exclusively.
Compression is level 9 with an empty filename and `mtime=0`, preserving exact
stdout bytes including invalid UTF-8. Determinism is for the same Python/zlib
implementation; no cross-version compressed-byte guarantee is asserted.
The completed gzip is fsynced and mode0400, then `prepared.json` publishes its
byte count/hash and source bindings. The 64 MiB cap is enforced while writing.
Interrupted/failed preparation leaves its reservation/files and publishes no
valid manifest. Nothing is overwritten or automatically removed.

After root reviews `prepared.json`, one explicit upload is:

```sh
python3 scripts/qa/campaign_artifact_upload.py put \
  --slot 00 --spool "$QA_UPLOAD_SPOOL"
```

The artifact is rehashed through its open descriptor. Before even connecting,
`dispatch.json` is exclusively created, fsynced, made read-only and its directory
fsynced. A concurrent or repeated PUT is refused locally. Only HTTP **201** with
exactly `{bytes, filename, sha256, status: "stored"}` and matching values becomes
`outcome: "stored"`. Boolean/float byte counts, duplicate JSON/header fields,
extra JSON fields, wrong hashes, incomplete responses and encodings are refused.
Known rejection codes stay `rejected`; all other nonaccepted responses and
transport failures stay `unknown`. `put.json` records the status/outcome without
retaining untrusted bodies. Exit 0 means stored, 1 means rejected/unknown, and
2 means local refusal/failure. Process exit alone is never workload acceptance.

Any dispatch journal, including a partial one or a journal with no result,
blocks PUT permanently. Do not delete it or reprepare in another spool. If the
result is unknown, stop and retain the original transport/storage evidence.
There is **no automatic GET or replay**. A separate root-authorized reconciliation
of a complete, matching dispatch journal is:

```sh
python3 scripts/qa/campaign_artifact_upload.py reconcile \
  --slot 00 --spool "$QA_UPLOAD_SPOOL"
```

This reserves `reconcile-dispatch.json` before one GET and writes a new
`reconcile.json`. It leaves the original PUT journal/result unchanged. A
reconciled result requires HTTP **200**, exact single Content-Length/hash/quoted
ETag/gzip-type headers, no content/transfer encoding, and a streaming body
length/SHA match to the reverified retained source artifact. The response body
is hashed in memory in bounded blocks; it does not replace or publish a local
artifact. Exit 0 means reconciled storage only. A 404/409, truncated body,
mismatch or timeout remains unknown and never authorizes replay. This helper
also refuses a second reconciliation; any further read-only investigation is
a separate coordinator action. A partial dispatch journal requires coordinator
reconciliation outside the helper, not guessed reconstruction.

## Host verification and retained failures

Run from this worktree, with all temporary files confined to `.tmp`:

```sh
PYTHONDONTWRITEBYTECODE=1 python3 scripts/qa/test_campaign_artifact_upload.py
PYTHONDONTWRITEBYTECODE=1 python3 scripts/qa/check_campaign_artifact_relay.py \
  --relay-source .tmp/control-qa-transfer-campaign2-20261124/relay.py \
  --output-parent .tmp/campaign-upload-validation-20261124
```

The first command uses only synthetic files/auth and loopback HTTP fixtures.
The second verifies the frozen relay source hash before importing definitions;
it never calls that module's `main`, reads its real token or uses its configured
base/port. It instantiates the exact handler on a fresh loopback port and owned
synthetic directory. The host-only UID/auth/transport substitutions do not exist
as CLI options in the upload helper. Keep Python assertions enabled for tests.
Fixtures are retained in unique `.tmp` directories; no cache cleanup occurs.

Final results: **32 host tests pass**, zero failures/errors/skips, plus **6/6
frozen-handler loopback compatibility checks**. These cover deterministic
retention of a failed run, all slot gates, incomplete/unbound sources, exclusive
reservations including concurrent PUT, filesystem/auth protections, size limits,
wire framing, exact/malformed receipts, credential-echo suppression, lost
responses, crash/partial journals, fsync failure, GET mismatch/truncation and
permanent refusal of replay after 404/409 or successful reconciliation.

The first host attempt recorded **28 setup failures** because the synthetic test
token's literal length was wrong; no helper request occurred. Its original log
and test source remain in `.tmp/campaign-upload-validation-20261124/` as
`host-tests-attempt1.log` and `test-attempt1.py`. The fixture correction then
passed 28 tests; adding four boundary/concurrency cases produced the final
32-test pass. All three logs and the exact-handler check are retained in the
[validation bundle](campaign-artifact-upload-validation/receipt.json), with
source/log SHA-256 bindings. Later passes do not replace the initial failure.
No device, public HTTPS transfer, cloud retrieval, production-readiness or
performance acceptance follows from these host results.
