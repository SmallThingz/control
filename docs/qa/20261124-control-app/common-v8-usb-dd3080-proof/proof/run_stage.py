#!/usr/bin/env python3
"""Record one exact invocation; preserve unknown outcomes and never retry automatically."""
from datetime import datetime, timezone
from pathlib import Path
import json, subprocess, sys
here=Path(__file__).resolve().parent
stage=sys.argv[1];command=sys.argv[2:]
assert stage and all(c.isalnum() or c=='-' for c in stage) and command
receipt=here/(stage+'-stage-exit.json')
record=dict(command=command,cwd=str(here),started_utc=datetime.now(timezone.utc).isoformat(),exit_code=None,outcome='unknown')
with receipt.open('x') as f:json.dump(record,f,indent=2);f.write('\n')
try:
    with (here/(stage+'.stdout.log')).open('xb') as out,(here/(stage+'.stderr.log')).open('xb') as err:
        result=subprocess.run(command,cwd=here,stdout=out,stderr=err)
    record.update(exit_code=result.returncode,outcome='terminal_observed',finished_utc=datetime.now(timezone.utc).isoformat())
except Exception as error:
    record['error']=type(error).__name__+': '+str(error)
    raise
finally:receipt.write_text(json.dumps(record,indent=2)+'\n')
print(json.dumps(record))
raise SystemExit(result.returncode)
