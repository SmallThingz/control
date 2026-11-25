# Ordinary903 short-navigation raw analysis

Completed analysis of root's four ordinary inputs in the unchanged 903/bd555/a0 app. This archive is separate from the fit/capture archive commit `4d23d00cae515676d09a541cbe6a2051d439af12`.

**Finding:** Settings has 48.43 / 20.94 ms of main-thread execution before its first frame, versus 2.94 / 1.73 ms runnable delay. Its first measure+layout totals only 1.29 / 0.55 ms. The source lead is pre-frame render/restoration work; the trace cannot attribute it to private Java methods or the marker patch.

- [Full findings and limits](evidence/FINDINGS.md)
- [Compact numbers and exact bindings](evidence/brief.json)
- [Complete summary, losslessly compressed](evidence/summary.json.gz)
- [All 69 app frame rows with exact expected matches](evidence/app-frame-rows.json.gz)
- [Original query/source/receipt inventory](evidence/manifest.json)
- [Next marker-capture reuse procedure](NEXT_CAPTURE.md)
- [Pending c93 inputs](next-capture.pending.json)

All 18 selected originals are stored verbatim or with reversible gzip compression. The full 4,191,465-byte trace, 3.2MB selected-row CSV and 1.6MB decoded selected rows stay on RD, bound by the archive manifest. No trace/APK/screenshots were copied here.

The two original processor queries exited0. The initial host CSV field-limit failure remains alongside its correction; saved output was parsed without rerunning the processor. Configuration error/data-loss flags for no periodic flush and DISCARD buffering remain explicit. Incomplete thread-state coverage, external boot/window attribution, overlapping inclusive slices and all original performance failures remain unchanged. No acceptance, new query, capture or test-suite run is claimed by this archive.
