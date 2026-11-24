# F1 normal USB app replacement — retained actual result

Root replaced QA f233 with **e0477f3824f6d75fea817844c328527701163b0003fe84be5ac483d495b61e53**
(Control fa370c / library a0e6cc) using normal `pm install -r --user 0`.
The retained final receipts report check **8/8**, stage **8/8**, install **7/7**.
PM directly records known exit0, drained `Success` plus LF, and empty stderr.
Root reported exit0 for each outer phase; separate outer-process terminal files
are not present in this packet.

QA UID11519 remained unchanged. Observer9b/UID11522, production public samples,
device identity, external Activity identity hash, focus and selected IME matched
at the retained endpoints. This establishes replacement only: it does not prove
private-data preservation/migration, continuous isolation, UI fit or performance.

The original `root-operation-01` preflight hold is preserved. Its complete QA
inventory comparison failed while only `global_registry_stdout_sha256` differed;
the three semantic QA values and other compared owned/public fields were equal.
Why the raw registry output changed is unknown. The assertion preceded admission
creation and wrapper invocation. Root's new `root-operation-02` changed only its
own namespace and that equality to the three semantic QA keys; other guards
remained unchanged. This does not assert unrelated package state was unchanged.

[Summary](summary.json) and [validation](validation.json) describe the retained
results. [The raw packet](actual-update-raw.tar.gz) preserves 46 original files
plus its manifest and summary: both root phase sources, original/corrected
preflights, fresh 90-second admissions, all check/stage/install receipts and raw
outputs, exact dcb wrapper/645 profile, and the four pinned support modules.
[The manifest](manifest.json) records every original RD path, byte count and hash.
The summary's PM stdout field uses an escaped display string; the original
8-byte stream is retained unchanged and validation also records decoded text.

Independent reviews are retained byte-exact under gzip:
[preparation](preparation-review.json.gz), [bound delta](bound-review.json.gz),
and [actual receipts/correction](actual-update-review.json.gz). Their original
and stored hashes are in validation. The original host fixture failure and
17 passing final controls remain in the updater's owned preparation namespace;
no tests, updater actions or phone observations were rerun for this archive.

Canonical RD root:
`/mnt/downloads/dev/ai/control/.tmp/f1-usb-app-update-20261124`.
The archive was collected only after root reported all three phases terminal.
F1 normal UI-fit work and the separate composite06fc observer remain outside
this replacement archive; observer9b was unchanged during the replacement.
