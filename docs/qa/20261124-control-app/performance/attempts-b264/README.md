# First physical performance attempts

These are failed/diagnostic captures, not accepted performance results. Both
used physical observer `360d221fed558d0c79c29c5b504a17b4b89cba3f8993a3143bfdb588021de954`.
The immutable registration, artifact binding, original strict analysis and
losslessly compressed raw records are retained alongside `manifest.json`.

| Attempt | Completed work | Result |
| --- | --- | --- |
| Baseline `eae025ec…`, source `058abc6`, library `2ad4807` | 85 navigation cycles; 86 memory snapshots | Focus lost before cycle 86 while the same Activity remained resumed, shown and attached. No app-caused transition identified. Two platform frame reports dropped. |
| Candidate `81b4d8f8…`, source `4eb949c`, library `b264272` | 100 navigation, 100 edit and 100 theme cycles; 301 snapshots | All work completed, but five platform reports dropped. Landscape-to-portrait geometry settled 99.6 ms after navigation began. Recorder-close assertion failed. |

The candidate followed the failed baseline after an artifact-transfer gap and
was explicitly diagnostic. It cannot repair that attempt or form an accepted
matched pair. The original campaign remains unqualified; no failed sample is
replaced or pooled into a later campaign.

Both recorders had zero internal copy, queue, serialization, write and snapshot
errors. Workers drained, files synced and listeners retired. The test's
`recorder_closed=false` failure flag does not imply an undrained worker.
Repeated positive frame-timeline IDs, usually with two deadlines one refresh
period apart, remain unresolved. No callback was selected, deduplicated or given
the more permissive deadline to manufacture a pass.

Candidate main-process CPU was 19,058 / 21,477 / 21,132 ms for the three
100-cycle blocks. These include the observer, node traversal and memory
sampling. They are descriptive totals, not app-only costs, a speedup or a
paired CPU result. Compositor correlation and a prospectively reviewed
measurement correction remain in progress.

The candidate's retained Home and Settings PNGs were visually inspected. In
the captured landscape state, the Home targets and Start action were visible;
the Settings header, theme choices and permission rows were readable, with
scrolling for remaining content. This is limited image review, not complete
responsive, accessibility or portrait qualification. Image hashes and retained
locations are in the manifest; no screenshots contain entered credentials.

Full raw transcripts also remain on the phone and RD at the manifest locations.
The temporary transfer service is separate from any QA application provider.
Its credentials are not part of these public artifacts.
