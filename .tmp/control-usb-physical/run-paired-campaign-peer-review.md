# USB paired driver: independent source review

**CLEAR for exact prepared source**, not campaign-start authorization.

Driver `run_paired_campaign.py`:
`356265253b44e39d7a108beecfd92f50f71edeca994f3e66ca1305dc13ceaa99`.
Producer commit: `837cd6275722efdb33f921286892fa3c2d07ba9a`.
Reviewed against frozen diagnostic d52cda78 and its already-reviewed f6/6ef/f07
boundaries. No source edits, device calls, test reruns or real campaign execution.

No concrete runtime/proof/order regression found. The runtime delta replaces
single diagnostic input selection with one registered slot; it retains the same
transport pinning, dispatch freshness, one consumed armed launch, complete output
drain, unknown-outcome retention and no replay. Installed target UID/APK and
observer UID/APK are compared with root-admitted slot identities, with production
separation retained. The full workload is unchanged; there is no runtime cap.

The fixed global order is full 0A1B followed by active 2B3A4A5B6B7A8A9B10B11A.
Manifest/start/admission hashes, unique predeclared nonces, exact prior directory
prefix, prior slot binding/terminal/raw hashes and reviewed strict evidence prevent
silent skipped/relabelled/failed-slot substitution. The analyzer's separate
explicit schedule amendment has its own review.

The exact observer profile20da and protocol hashes are required. The actual
canonical374625/binder8e1 receipts use source_commit for target e4, distinct from
observer dd308; the current checks agree with those schemas and bind both APK arms.
Candidate changes require new root-reviewed manifest/provenance and two-app/link
proofs. A changed observer cannot enter this fixed-a78 driver merely by replacing
an admission or manifest field.

## Trust boundary and remaining limits

Provenance, candidate readiness and strict-analysis documents are hash-bound
upstream root-review assertions, not independently replayed validators in this
driver. The explicit approval booleans are meaningful only under that contract.
A shell exit0 is not JUnit, preservation, strict metric or performance acceptance.
After-state receipts and external reviews remain necessary. Current pending
inputs stay unapproved; the known failing candidate is not authorized for a campaign.

Final producer controls: 23 PASS, 0.600s, subprocess exit0. This reviewer rehashed
and read the retained final evidence, without rerunning it:

- Test source: `2c69bcb02677bc32d2fada2bbc1e7d0c7cf1a852f9c072ecbea9bf6db90552f4`.
- Final stderr: `08eac2977fdb742a1861e91c5905475e99c0530dac2b4acb1a8cb441d43d5f13`.
- Final stdout empty; result03 binds exact driver/test and forbidden sockets.
- Earlier18/21-pass records remain separate; the18-pass record did not validate
  the subsequently changed harness. No history was relabelled.

An initial review note about missing observer-profile pinning was withdrawn
immediately: current356265 already contains the exact20da check at line90.
There is no open finding on that point.
