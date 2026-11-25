# Outline candidate build

Exact Control c73aef34ddfb4e1be5cac5e36cd4a0a62b79460f, tree34def7102c154c034babd4f377571409532ea1d7, direct parent7530138778fd37429fe5d9f00834b32426edfd2e. NativeUI40b5aaf710af213eee30a5b2da619ee18d1e5da7. Only Control pin/source manifest changed.

Source freeze: source-prep/source-freeze.json (SHA2560643ed06a9ffafcae9f45e5d8150a34a55f42aadc3001847818e85889e8c7841). Both candidate branches published and verified; source-prep/publication.json. Root source-review receipt retained under source-prep/fixed-40b5-review.json.

Producer adaptation, exact commands, paths, signers and limits: pipeline-prep/REUSE.md; exact script hashes/diffs in pipeline-prep/manifest.json and adaptation.json. No host regression replay, no mounted fixture assembly, no device actions or deployment.

RD root: /mnt/downloads/dev/ai/control/.worktree/outline-coherence-qa-rd
RD prep: /mnt/downloads/dev/ai/control/.tmp/outline-coherence-build-prep-20261125
QA evidence: RD root/.tmp/qa-build-outline-coherence-20261125
Release evidence: RD root/.tmp/release-build-outline-coherence-20261125

Setup completed0 in session281474976711450 (original66156, terminal66168); setup-only.log and setup-receipt.json. Actual QA+capture+release+sign/audit dispatch original66233/session281474976711455, launched once using `python3 -B <RD prep>/drive-pipeline.py`; exact invocation/session stored in dispatch.json. No time or compute watchdog.

Build driver runs57 focused app JVM tests then explicit app AndroidTest compilation, both lint models, QA lint and assembly. Immutable source/JAR/model/APK capture and pack follow. Release lint/assembly and existing7ec signing/current-production audit follow. QA cloud signing separately uses existing52e signer after exact unsigned transfer/hash.

Five mounted Android methods remain COMPILED_NOT_RUN. Newton owns a separate test-only floating protocol descendant and Halley review. Future fixture packaging requires separately reviewed identity/custom runner and production equivalence; it is excluded from this pipeline.
