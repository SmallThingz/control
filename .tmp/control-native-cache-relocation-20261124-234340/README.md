# Verified cache relocation and Git packing receipts

Root authorized relocating two quiescent, regenerable Cargo dependency-cache directories to RAM while preserving their original paths. The completed relocation recovered an observed 141,352,960 bytes (134.8 MiB); unrelated concurrent filesystem activity can affect this before/after measurement.

- `app/build/native/phone-bridge/release/build` now links to `/dev/shm/control-native-cache-relocation-20261124-234340/.tmp/host-release-build` (301 files).
- `app/build/native/phone-bridge/aarch64-linux-android/release/build/rmcp` now links to the sibling `arm64-release-rmcp` (14 files).

The [completion receipt](receipt.json), [executed source](relocate.py), and per-directory copy/exchange/completion records retain the actual operation. Every regular file was SHA-256 verified, with modes, ownership, modification timestamps, and extended attributes preserved. Only verified redundant disk copies were released after the atomic path exchange. The original paths resolve to the complete RAM contents. These are regenerable caches; APKs, canonical evidence, source, and Git history were outside the move.

The subsequent [independent readback](independent-readback.json) rehashed all 315 files through the resulting paths against a separately captured manifest. Its own prepared relocation stopped before mutation when the completed symlinks were encountered; its RAM copies and original guard-failure tool output remain retained. No second relocation ran.

Full cache inventories remain at the exact RAM paths and hashes in `receipt.json`, with byte-identical local copies `host-release-build-before.json` and `arm64-release-rmcp-before.json`. They are intentionally excluded from this compact commit. The [audit-copy receipt](audit-copy-receipt.json) indexes the local copies. No cache contents are committed.

Earlier Git loose-object packing is preserved separately in [batch 05](../control-git-object-packing-20261124/batch-05.json) and [batch 06](../control-git-object-packing-20261124/batch-06.json), alongside the batch-06 source. Batch 05 records 269 objects; batch 06 records 193 with exact inventory verification and full original-content readback. Original raw inventories/logs remain local at their recorded paths, outside this compact commit. Neither operation used `git gc`, unreachable-object pruning, ref/history rewriting, or canonical-artifact removal. These receipts are historical; packaging did not repeat either operation.

This commit contains audit material only. No build, device action, runtime test, new packing, or additional relocation was performed for packaging.
