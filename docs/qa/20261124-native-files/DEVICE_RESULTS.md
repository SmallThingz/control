# Actual Android file-helper results

Native tree `2ddf52758672de6dc3ae087552d7b77dfc29d046`, candidate SHA-256
`5d07bd8e98e08932a86af30b2bb9df1a69f1ead0a458768cfe74bcb72da9d7c1`, was
compared with the installed public helper
`ac880734b86ec8d2344ed52ae4e8fb887f2d73f442f79a2da1eb5055c97aaf23`.
Both helpers received identical bounded requests under root on CM. Public APK
extraction provenance, raw compressed reports, full hashes and cleanup receipts
are in `device-evidence/manifest.json` and `extraction-and-cleanup.json`.

Final qualifier `90e9a84` passed 530/530 checks on POSIX storage. Downloads passed
524 checks with zero failures and six explicit symlink skips (ENOSYS); its
report therefore says incomplete rather than pretending unsupported operations
passed. The POSIX run covers those symlink-refusal cases. Every planned benchmark
sample completed successfully. Final fixture cleanup removed 20 POSIX and 18
Downloads entries; all 13 transferred/report files and two empty QA parents were
then removed. CM remained available and the compute claim was released.

Downloads reports O_TMPFILE unsupported (errno 95). Both helpers visibly used
named staging there, verifying the candidate fallback on the actual filesystem.
On POSIX, baseline staging was named; candidate staging was not observed at
readiness, consistent with but not proof of anonymous staging.

Original failures remain preserved. A separate diagnostic established ctime
retreat after ignored Downloads chmod while bytes stayed equal, causing both
helpers to refuse the first operation without modifying the target. The revised
harness isolates capability calibration on another owned file; it records that
Downloads did not apply the requested permission mode. It does not retry failed
operations or weaken production guards. See the README for that exact distinction.

## Paired timings

Times are milliseconds; counts are per helper. Order alternates AB/BA. Each
operation starts a new helper process. Transfer measurements include the local
Python protocol peer. Caches were not flushed; thermal/refresh conditions were
not controlled. These measurements characterize helper costs, not application
startup, rendering, sustained transport or a production performance verdict.

| Filesystem | Operation | Pairs | Baseline median | Candidate median | Baseline p95 | Candidate p95 |
| --- | --- | ---: | ---: | ---: | ---: | ---: |
| posix | cold_spawn_cd | 20 | 22.17 | 22.35 | 25.47 | 26.29 |
| posix | download_1mib | 10 | 43.84 | 49.26 | 51.40 | 55.85 |
| posix | read_1mib_hash_page | 10 | 36.02 | 36.80 | 39.30 | 49.79 |
| posix | small_read | 100 | 22.30 | 21.75 | 27.53 | 25.78 |
| posix | small_write | 100 | 23.08 | 29.38 | 27.20 | 37.91 |
| posix | upload_1mib | 10 | 63.25 | 69.86 | 69.83 | 79.93 |
| downloads | cold_spawn_cd | 20 | 21.75 | 21.59 | 27.66 | 27.05 |
| downloads | download_1mib | 10 | 47.00 | 47.02 | 64.88 | 57.81 |
| downloads | read_1mib_hash_page | 10 | 41.97 | 40.83 | 45.10 | 44.04 |
| downloads | small_read | 100 | 22.19 | 22.04 | 26.15 | 26.80 |
| downloads | small_write | 100 | 29.26 | 34.33 | 35.28 | 43.09 |
| downloads | upload_1mib | 10 | 84.36 | 87.04 | 95.15 | 103.71 |

The candidate adds roughly 5–6 ms median small-write latency in these runs while
adding durability/staging protection. Do not present this as a speedup. Preserve
raw samples and baseline comparisons when judging the overall app budget.

Remaining native limits include optimistic metadata checking against unrelated
writers (not atomic compare-and-swap), explicit committed-durability-unknown
reconciliation, and named-stage crash orphans on filesystems without anonymous
staging. This evidence does not qualify MediaStore/SAF, other UIDs/backends, the
full app transport or the release update path.
