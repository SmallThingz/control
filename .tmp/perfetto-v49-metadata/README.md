# Perfetto v49.0 Linux-amd64 metadata review

Selected artifact: `trace_processor_shell`, **10,935,344 bytes**.
SHA-256: `6af6f87e6521eec186e74c68c0c6eeeeb557556e368d0e4f563be5ce5d9d936b`.

Exact published URL:
https://commondatastorage.googleapis.com/perfetto-luci-artifacts/v49.0/linux-amd64/trace_processor_shell

Official immutable provenance manifest:
https://raw.githubusercontent.com/google/perfetto/4a4cedaaf93cbcb9660038703958c775d4844680/python/perfetto/prebuilts/manifests/trace_processor_shell.py

Official roll commit:
https://github.com/google/perfetto/commit/4a4cedaaf93cbcb9660038703958c775d4844680

That commit is titled `Roll prebuilts for v49.0` (2025-01-06). Its manifest
explicitly names v49.0 and supplies the URL, size and SHA above. The manifest
at source tag **v50.0** is byte-identical. The manifest at source tag **v49.0**
still pins **v48.1**; its different entry is preserved separately and must not
be used to select the requested v49.0 binary. No version URL was guessed.

The official v49.0 release is also published at:
https://github.com/google/perfetto/releases/tag/v49.0
Its `linux-amd64.zip` asset is a separate 9,449,454-byte container; do not apply
the standalone binary's SHA or byte count to that archive.

Validation: parsed the manifests as literal data, checked the unique
Linux-amd64 entry and version declarations, confirmed v50/immutable-manifest
byte equality, and received HTTP 200 with Content-Length 10935344 from a
HEAD-only request to the selected binary URL. Metadata GETs and the binary
HEAD rejected redirects and used no automatic retry. No binary body was read,
downloaded or executed. No CM/RD action or build occurred.

The binary SHA is official-manifest metadata, not a locally computed binary
hash or runtime version verification. A later authorized RD download must
match the exact size and SHA before execution; retain its --version output
separately. This packet contains metadata and source-manifest snapshots only.

`metadata.json` retains source URLs, response hashes, roll/release metadata,
HEAD response headers and explicit validation limits. `SHA256SUMS` covers all
four evidence files. Directory mode is 0700; files are 0600.
