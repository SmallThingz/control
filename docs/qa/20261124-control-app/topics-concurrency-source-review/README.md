# Topics concurrency source review — closed

This compact packet preserves a read-only review of Control source
`bd555487b3c746c65006b606fe1dab2ac7197977` and one synthetic in-memory SQL probe.
It establishes a plausible contention path in the phone-local topic engine;
it does **not** attribute the reported live DC `database locked` failures to
this repository or prove a one-second stall. No product patch is proposed.
The topics lane is closed and does not block signed903e qualification.

Control bundles the topic engine imported from `codex-tracked`, as recorded in
[provenance](../../../../topics/PROVENANCE.md). This checkout owns the Android
`messaging` implementation and its app-private database. The live DC `message`
broker's deployed source/revision was not established or inspected.

The source creates a connection, sets WAL and applies schema on each call.
Every dispatch then uses `BEGIN IMMEDIATE` and GC, including nominal reads and
claim reconciliation. Native calls can run concurrently under a shared data
lock, and non-messaging calls can trigger an additional inbox query. These are
source mechanisms that can contend; live contention duration and cause remain
unmeasured.

The exact receipt-expiry query scans all receipts. The retained probe used
SQLite 3.53.1, synthetic unexpired rows, `:memory:` databases and no concurrent
workers. Each timing is the median of three deletion calls; no rows expired.

| Retained receipts | SQLite VM instructions | Median deletion time |
| --- | ---: | ---: |
| 10,000 | 40,008 | 0.321782 ms |
| 100,000 | 400,008 | 3.664333 ms |

The 100,000-row result demonstrates linear scan work, **not** the cause of a
one-second lock failure. It excludes file I/O, WAL contention, Android runtime
cost and live DC workload. A diagnostic index created only in memory reduced
the 100,000-row query to 12 instructions. That is not a migration proposal:
the archive validator compares the complete SQLite schema, so an uncoordinated
index change would violate archive compatibility. Production schema, timeouts,
retries, TTL and idempotency remain unchanged.

The unchanged renewal expiry is intentional. Phone-topic renewal uses
`min(now + seconds, lease.started + 120)`, preserving the original absolute
120-second lifetime. `renewed=true` does not promise a later expiry, and
`request_id` is not a renew parameter. No cap was relaxed.

Exact original evidence is retained without rewriting:

- [Review and source pins](review.json): findings, ownership boundary, renewal
  explanation and all 13 source hashes.
- [Synthetic probe](receipt_scan_probe.py): source-derived SQL only; no engine
  import, live database or device access.
- [Original probe result](receipt-scan-probe.json): plans, all timings and VM
  counts, source/probe hashes and explicit limits.
- [Archive manifest](manifest.json): hashes, sizes and original evidence paths.

Packaging copied three small originals and checked hashes, JSON, source pins,
links and whitespace. It did not rerun the probe, tests, builds or analysis.
Original absolute paths and the review's historical `git_writes=false` field
are preserved verbatim; this documentation-only archive commit is subsequent.
No source copies, databases, screenshots, binaries or private claim tokens are
included. No live DB/daemon/process/device inspection, production edits or
runtime/performance acceptance occurred in this lane.
