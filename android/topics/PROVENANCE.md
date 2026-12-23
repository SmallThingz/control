# Topics engine provenance

`topics.py` and `test_topics.py` were originally imported byte-for-byte from the user-owned `codex-tracked` repository at commit `e231b2727e7afad96e1d535fc95cedf6358fc7f6`. The upstream checkout is at `/home/a/js/codex-tracked`. No separate license file was present at that commit.

| Upstream path | SHA-256 |
| --- | --- |
| `remote-threads/topics/topics.py` | `d8adb7a4ac1bf39d5e036785167b7d7374d8322c68924084d97031537dada871` |
| `remote-threads/topics/test_topics.py` | `dab61cd0b7a8f4031ef7fd87e5c9eda761f8e26bc8c2c014a22ca3cfa5044513` |

Control commit `f6c7678defe423dd9442e78e290504645e6705a8` applies the reviewed lease
patch. The engine applies the existing phone lease limits to
`resource/control-phone-rpc` and preserves retries of legacy default-duration
claim receipts. The test suite covers both behaviors.

| Control path after the patch | SHA-256 |
| --- | --- |
| `app/src/main/python/topics.py` | `f134aa175d0c1f2650544a70786ff28c0b07570a68d807cce2a27b23bd228c25` |
| `topics/test_topics.py` | `4925cc51436b0fcba4dc1e50beb74a2cff2d663f3a7283085b5054ab6acaa75e` |

## Native Android implementation

Control now implements the same database protocol in `PhoneTopics.kt`,
`PhoneTopicsDatabase.kt`, and `PhoneTopicsArchive.kt`. The historical Python
sources and their tests remain in Git history; they are no longer packaged.
Existing database tables, message receipts, subscriptions and lease fingerprints
remain compatible. Each call owns and closes its SQLite connection.

The Android tests `PhoneTopicsTest` and `PhoneTopicsArchiveTest` cover messaging,
lease limits and expiry, retries, transaction rollback, legacy data, consistent
WAL snapshots, import validation and cleanup. The migration passed 35 tests
using Robolectric 4.18.1, SDK 36 and native SQLite, including original-engine
database and WAL fixtures. The original 46-test baseline also passed before
retirement. These host results do not establish physical-device acceptance.
