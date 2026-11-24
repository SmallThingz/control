# Admission probe evidence: qualified facts and remaining limits

This review reads existing local receipts only. It does not perform another device
run. The executed candidate was library `5f26bbc` with harness `30fdf4c`; the current
parser/allowlist follow-up is a different source revision and has host tests only.

Source receipts are under `/workspace/control/.tmp/qa-admission-evidence/`:
`admission-probe-stream.txt`, `admission-cleanup.txt`, and `ime-control-a.json`.
The first file is 65,547 bytes including recorder framing. Its immediate baseline
is truncated to a tracker tail; the after-snapshot is complete. The earlier control
snapshot is complete but has a different primary UID, so it is not a substitute
for the missing immediate baseline. No receipt is repaired or overwritten here.

## Established for this one probe

- The receipt identifies owned display 239 and UID 10704. Ten ordered phases span
  uptime `380399828..380400851` (display creation through reported release).
- `prepared_before_onCreate` precedes resume/window-add verification and first
  attachment. The reported flags retain ALT_FOCUSABLE_IM, exclude NOT_FOCUSABLE,
  and retain the ALWAYS_HIDDEN state bits through attachment.
- Own-window PixelCopy sampled 320×720 with 13,280 magenta samples. The local
  click changed fixture state. Instrumentation reports `OK (1 test)`, 1.067 seconds,
  exit 0, one tracked Activity and owned-display release. These are correctness
  observations, not an app-performance measurement or real input delivery test.
- The complete after-snapshot retains 16 show/hide and 32 start-input entries.
  The latest show/hide uptime is `380353158`; the latest start-input uptime is
  `380388175`, targeting display 0. No retained show/hide or start-input entry lies
  in the probe interval. The oldest retained entries precede the interval, which
  supports the absence of these recorded transitions during the probe.
- The cleanup receipt includes a successful removal response and a later metadata
  snapshot. Root reports the owned QA package, APK and reducer removed. The stored
  after/cleanup snapshots show primary-client activity at display 0, with shown
  state false. Their primary UIDs differ, consistent with continued primary use;
  that does not invalidate the own-window render/click result.

## Not established

- Exact before/after primary window continuity: the immediate baseline was lost,
  and `mCurrentFocus` is absent from the after-snapshot produced using the narrower
  window dump. Root's live observations cannot reconstruct the missing receipt.
- Complete request/target attribution: schema 1 discarded the bare hash/title
  window identities as unknown. The original names cannot be recovered from that
  reduced JSON. The new bare-name parser applies to future transient input only.
- A universal zero-IME-side-effect claim: absence of retained show/start entries
  supports this run but does not cover every OEM routing event or an unrecorded
  transient. Tracker wall timestamps are not silently treated as uptime.
- Wrapper, permission, sensitive-modal, real IME, TalkBack, hover, normal Control
  runtime, release, or performance qualification. No such tests ran in this probe.

Normal primary-user activity need not be prohibited. The cheapest evidence repair
for a later root-authorized test is separately persisted bounded snapshots,
primary-focus metadata present, and phase/history correlation. No blind rerun or
idle-phone requirement follows from this review.

## Follow-up validation

The offline reducer summarizes all parsed records before bounding output. The
retained snapshots reduce to roughly 2.4–2.7 KiB each (exact size depends on supplied
interval/identity parameters), with missing identities and clocks still explicit.
Tests include bare-name privacy, identical wrapped/bare identity, early QA events
buried in long histories, unknown-time QA relations, state overflow, a forced
budget fallback, same-sequence reset and recorder-sized stress inputs. Host tests
never manufacture isolation acceptance or allow an external-primary SHOW to
override QA-target involvement.
