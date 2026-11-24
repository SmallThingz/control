#!/usr/bin/env python3
"""Supply on-device fresh focus/rotation to the unchanged guarded QA launcher."""
import argparse
import hashlib
import os
from pathlib import Path
import re
import runpy
import sys
import time

p = argparse.ArgumentParser()
p.add_argument('--attempt', required=True)
a = p.parse_args()
assert re.fullmatch(r'final-e4-visible-[a-z0-9-]+', a.attempt)
base = Path('/data/local/tmp/control-qa-active-recovery-20261124')
assert os.geteuid() == 0
assert hashlib.sha256((base/'qa_recovery.py').read_bytes()).hexdigest() == '8cd277547dbeb00ca0ee3eb7c9de4a3c44900c72b1736d2657b2c577819ba7e2'
launcher = base/'launch-floating-e4-v1.py'
assert hashlib.sha256(launcher.read_bytes()).hexdigest() == '0264144a8a4cb4338e68af853b4c04988ce1b1f7dde7ae52f7467c488d39adeb'
import qa_recovery as q
w = q.command('/system/bin/dumpsys', 'window', 'displays')
focus = re.findall(r'(?m)^\s*mCurrentFocus=Window\{[0-9a-f]+ u0 ([A-Za-z0-9_.$]+/[A-Za-z0-9_.$]+)\}\s*$', w)
rotations = re.findall(r'\bmDisplayRotation=ROTATION_(0|90|180|270)\b', w)
assert len(focus) == 1 and len(rotations) == 1
rotation = int(rotations[0])//90
assert rotation in (0, 1, 3)
rect = [0, 250, 1220, 2202] if rotation == 0 else [1020, 80, 2240, 1910]
sys.argv = [str(launcher), '--attempt', a.attempt, '--focus-component', focus[0],
            '--admitted-until', str(time.time()+90), '--rotation', str(rotation),
            '--rect', *map(str, rect)]
runpy.run_path(str(launcher), run_name='__main__')
