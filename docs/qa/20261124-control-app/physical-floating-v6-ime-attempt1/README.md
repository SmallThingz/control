# Physical floating v6: attempt 1 blocked at preflight

**BLOCKED PREFLIGHT**, before test installation, instrumentation or helper
launch. This is not an executed JUnit or app failure. The coordinator reports
that the expected old QA task **8804** was already absent; no cause is assigned
to its disappearance.

[The exact stderr](preflight-stderr.txt) is **229 bytes**, SHA-256
`22adb0903d690899c9161f12535c73b0db5fa1f84087f13ca6c7f53be5895d57`,
and records `AssertionError: QA inventory changed` at line **32**. That line
matches the [supplied collector](run-physical-ime-v6.py.txt):

```python
old_tasks=tasks();assert old_tasks==[8804],'QA inventory changed'
```

The collector is **7,269 bytes**, SHA-256
`24b3a53c57fdf29dde26a9e3311585eb1769d3fad64074684ad53c503b8d4cc9`.
Source review confirms the assertion precedes the install, instrumentation and
external launch paths. Initial metadata collection and output-directory creation
occur earlier; this is not a claim of zero preflight activity. The supplied
stderr has no numeric outer exit-code receipt, so none is invented.

Comparison with [attempt 2's collector](../physical-floating-v6-ime-attempt2/run-physical-ime-v6-attempt2.py.txt)
finds exactly two changes: the output directory suffix and the strict expected
inventory, `[8804]` to `[]`. No harness source or admission/geometry rule changed
between those collector files. Attempt 2 then executed one JUnit test and
[failed before visibility](../physical-floating-v6-ime-attempt2/README.md);
it remains a separate failed run, not a successful continuation of this preflight.

[verification.json](verification.json) records the source/traceback comparison
and its limits. [manifest.json](manifest.json) binds exact original and archive
hashes/sizes. No script was executed, no device was operated, and no app source,
credential, APK or screenshot was copied for this archive.
