# Retained installer peer-review failure

Original reviewed source: `usb_stage_install.py`, SHA-256
`347f55004c75e537b2e6c7f1dfd4388a7e0de45df4ecdf44a68de19cada7c6e5`.
This records the original offline reproduction from the peer review before
the correction. No device, ADB connection, install or staging was performed.
The original failure is not relabeled by the subsequent fix.

For each collector, a fake Adb.shell returned exit0 and blank stderr, and fed
stdout containing its recognized header followed by:

```text
*** SERVICE 'activity' DUMP TIMEOUT (10000ms) EXPIRED ***
```

The original filtered_dump discarded that diagnostic. Its result was accepted
by process_sample/service_sample as an empty sample. The observed output was:

```text
processes {'accepted_sample': [], 'timeout_discarded': True, 'retained': 'ACTIVITY MANAGER RUNNING PROCESSES (dumpsys activity processes)'}
services {'accepted_sample': [], 'timeout_discarded': True, 'retained': 'ACTIVITY MANAGER SERVICES (dumpsys activity services)'}
source_sha256 347f55004c75e537b2e6c7f1dfd4388a7e0de45df4ecdf44a68de19cada7c6e5
```

Original reproducer (requires the original source bytes, never the corrected
file; loading the module does not call main):

```python
from pathlib import Path
import hashlib, types

path = Path(ORIGINAL_SOURCE_PATH)
raw = path.read_bytes()
assert hashlib.sha256(raw).hexdigest() == (
    '347f55004c75e537b2e6c7f1dfd4388a7e0de45df4ecdf44a68de19cada7c6e5')
m = types.ModuleType('usb_review')
m.__file__ = str(path)
exec(compile(raw, str(path), 'exec'), m.__dict__)

class FakeAdb:
    def __init__(self, header): self.header = header
    def shell(self, argv, *, sinks):
        sinks[0]((self.header + "\n\n*** SERVICE 'activity' DUMP TIMEOUT (10000ms) EXPIRED ***\n").encode())
        return {'exit_code': 0, 'stdout': b'', 'stderr': b''}

for kind, header in (
    ('processes', 'ACTIVITY MANAGER RUNNING PROCESSES (dumpsys activity processes)'),
    ('services', 'ACTIVITY MANAGER SERVICES (dumpsys activity services)'),
):
    filtered, meta = m.filtered_dump(FakeAdb(header), [], kind)
    sample = m.process_sample(filtered, 11316) if kind == 'processes' else m.service_sample(filtered)
    print(kind, {'accepted_sample': sample,
                 'timeout_discarded': 'DUMP TIMEOUT' not in filtered,
                 'retained': filtered.strip()})
print('source_sha256', hashlib.sha256(raw).hexdigest())
```

Android16 native [dumpsys.cpp](https://android.googlesource.com/platform/frameworks/native/+/refs/heads/android16-release/cmds/dumpsys/dumpsys.cpp)
prints timeout diagnostics on stdout and its main command path returns0. Thus
shell exit0 alone does not establish complete dump coverage.

## Correction review

Corrected frozen source SHA-256:
`f6f85f45fe94c493c2634990c8f60b4331051532acd99c1421e4c8607eb542e6`.
Source review confirms pre-filter diagnostic rejection throughout the stream,
the process completion trailer, and an explicit service coverage boundary.
Header-only output holds; recognized complete empty output remains valid.

Owner-retained [13-test log](offline-tests-02.log), verified SHA-256:
`06b8e887bf455c3957776987b24ffeb7299a8fe2ba5c00c44785e78c20952d8b`.
Owner-retained [final focused guard log](offline-dump-guard-03.log), SHA-256
`535da0b70f39a701403a5021a588ea46429af7835ef6514a88481da927707c20`,
passes after the final diagnostic-pattern expansion. Reviewed tests include
diagnostics before and after boundaries, fragmented lines, missing completion,
and complete empty samples. These tests were inspected, not rerun by the peer.
The owner's original syntax-failure log01 remains untouched.

The original blocker is closed for this exact source. Runtime parser
compatibility is still pending root's separate read-only check. This is not a
device staging, installation, preservation or production-acceptance result.
