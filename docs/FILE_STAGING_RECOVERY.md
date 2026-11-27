# File staging compatibility and recovery

## Implemented behavior

On Android, the file helper uses named staging upfront for ordinary application
identities: effective UID modulo 100000 in 10000..19999, including secondary
users/profiles. This policy covers upload, write, and patch; it does not attempt
anonymous creation or publication first. Named staging creates a random
`.rc-file-*` entry in the destination directory with
`O_CREAT|O_EXCL|O_NOFOLLOW`, initially mode 0600. Linux and other Android
identities, including root, shell, SDK sandbox, and isolated IDs, retain the
`O_TMPFILE` preference and existing named fallback for unsupported creation
(`EOPNOTSUPP`, `EINVAL`, `EISDIR`, `ENOSYS`, or the old-kernel `ENOENT` case).
Permission, capacity, and I/O failures are not retried as capability failures.
There is no filesystem exclusion in the user-facing file contract and no
mandatory anonymous-staging requirement.

The named path uses `renameat` for replacement and `renameat2(RENAME_NOREPLACE)`
for create-only operations. It does not require hard links. Both paths retain
the existing digest/metadata guard, metadata preservation, deadlines, transfer
digest verification and commit approval. The source entry's identity is checked
before publishing a named stage. Ordinary cleanup checks the exact stage's
identity, leaves an observed unrelated replacement alone, and does not scan
filename prefixes.

The helper synchronizes file data before publication and the parent directory
afterward. If publication succeeds but parent synchronization fails, it returns
`status: error, error: committed_durability_unknown`. The destination has been
published: callers must reconcile it, not assume it is unchanged or replay the
write. This error is valid only for write, patch, and upload receipts. Downloads
and image reads retain their existing protocol and validation.

## Evidence and residual risk

The coordinator's 2026-11-24 CM root probe reported anonymous create/link and
directory synchronization working in `/data/local/tmp` and Termux home, but
`O_TMPFILE` creation returning errno 95 in `/storage/emulated/0/Download`.
The tiny probe fixtures were removed by the coordinator. Actual Android-helper
validation across the admitted backend UIDs remains coordinator-owned.

This is consistent with primary sources: Linux's
[FUSE tmpfile operation](https://github.com/torvalds/linux/blob/v6.6/fs/fuse/dir.c#L868-L882)
requires daemon implementation; the inspected AOSP
[MediaProvider operation table](https://android.googlesource.com/platform/packages/providers/MediaProvider/+/refs/heads/main/jni/FuseDaemon.cpp#2348)
registers create/rename and directory sync, but no tmpfile or hard-link handler.
Underlying ext4/F2FS support alone does not establish support through the FUSE
mount or for every backend UID.

Focused native tests run the actual helper with a child-only seccomp filter
returning `EOPNOTSUPP` for `openat(O_TMPFILE)`. Other operations remain actual
syscalls. They cover named fallback create, replace, UTF-8 write/patch/read,
binary upload/download and hashes, interruption, corrupt data, missing approval,
late approval, competing destination creation/replacement, and symlinks.
Backend tests exercise both staging paths' post-publication sync errors and
expired commits. No production test switch is added.

**Residual P2, not fixed by the fallback:** SIGKILL can leave the named stage,
up to 100 MiB per interrupted upload. Repeated kills can accumulate files; there
is currently no aggregate orphan quota or durable recovery journal. A regression
test deliberately verifies this limitation instead of claiming crash cleanup.
Anonymous staging avoids incomplete/unapproved-upload orphans where supported,
but its replacement path still has a brief post-approval link-to-rename window.

The existing replacement guard is optimistic. The directory lock serializes
cooperating helpers, but an unrelated writer can still change the destination
after final metadata validation and before rename. This work does not claim
atomic compare-by-hash replacement or change that contract.

## Why cleanup needs a protocol change

The current parent/receipt model cannot safely recover a killed named stage:

- `phone-files` reads one JSON request from stdin and emits one final JSON result.
  `PhoneFiles.receipt` rejects truncated or extra output. A killed helper emits
  no stage identity. Adding stdout events would break this receipt contract.
- Text write and patch have no separate control channel. Binary uploads have an
  authenticated loopback stream, but it carries payload/hash and final approval,
  not a stage-registration acknowledgment or durable ownership record.
- `PhoneExecution` routes through Android ProcessBuilder, root `su`, the Shizuku
  service, or a Termux command/callback. Cancellation and callback timeout can
  yield `unknown`; they do not uniformly establish that the actual file writer
  has exited. The existing directory lock is held across staging and commit.
- Upload bytes stream from HTTP into the helper; there is no durable parent-side
  copy or stage ledger from which to infer partial ownership after a crash.

Consequently, an in-memory filename list, a final receipt field, or a prefix
sweep would not complete recovery across all file operations and backends.

## Reviewable follow-up design — not implemented

Introduce a versioned private control channel for **all mutations**, keeping
stdout as one final receipt and retaining the current data protocol for reads.
The app owns the durable journal in private app storage; helpers running as
other UIDs communicate over an authenticated per-operation channel. No public
tool may supply a cleanup path or select arbitrary journal records.

1. **Reserve and prepare.** Before helper launch, allocate an operation nonce,
   random stage basename and bounded record/byte reservation. A proposed initial
   envelope is 16 records and 200 MiB of stage reservations, accounting for
   unresolved records across restarts. These limits require performance and
   admission review; they are not implemented guarantees.
2. **Pin and register.** The helper validates UID, opens the approved parent,
   acquires the existing directory lock, and reports its parent identity. The
   app durably records the prepared operation before authorizing creation. After
   exclusive creation, the helper reports the exact stage identity. No payload
   bytes may be written until the app durably acknowledges that identity.
3. **Publish explicitly.** After content/metadata synchronization, persist a
   `COMMITTING` phase before granting commit. Never interpret a lost commit
   acknowledgment or an absent staging name as proof of success or failure.
   Preserve the current `committed_durability_unknown` distinction.
4. **Recover under the original authority.** A cleanup helper uses only an
   authenticated app journal record and the original backend/UID. It must
   acquire the directory lock, reopen and validate the recorded parent, then
   check the exact relative stage name without following symlinks. A live
   writer holding the lock prevents cleanup. A verified pre-commit stage can
   be removed and the directory synchronized before releasing its reservation.
5. **Preserve ambiguous state.** Never delete the destination. An unregistered
   empty stage, changed parent/mount identity, replaced entry, or uncertain
   publication stays unresolved and charged against admission. Do not silently
   retire records to make room. Reconciliation must expose uncertainty and must
   not replay a write.

The journal is necessary, but not sufficient for an unconditional hostile-
directory safety claim: checking inode identity and then unlinking a pathname
is not an atomic conditional unlink. A protected same-filesystem staging
namespace, or a conservative no-delete policy for ambiguous namespaces, must
be part of the security review. FUSE inode identities can also change across
remounts; recovery must not reinterpret an old inode number as ownership proof.

Expected implementation spans `PhoneFiles`, `PhoneSession` file admission,
`PhoneBinaryTransfer`, a new durable stage owner, backend lifecycle handling,
and the native helper/request protocol. It needs kill tests at every handshake
and publication boundary, parent restart tests, UID/permission-revocation cases,
quota exhaustion/recovery, and real Android/Termux/Shizuku/root shared-storage
checks. This is an application/helper lifecycle change, not a local filename
cleanup patch. No partial recovery mechanism is represented as complete here.
