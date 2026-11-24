#!/usr/bin/env python3
"""Retain one exact replay invocation and its actual terminal outcome; no retry."""
import json
from pathlib import Path
import subprocess
import sys

here=Path(__file__).resolve().parent
attempt=here/'attempt-f23305fa1652303d7d1855ffece459188a9dafc9c168459f54f138badf023c4e'
stage=sys.argv[1];command=sys.argv[2:]
assert stage and all(c.isalnum() or c=='-' for c in stage) and command
receipt=attempt/(stage+'-stage-exit.json')
assert not receipt.exists()
record={'command':command,'cwd':str(attempt),'exit_code':None,'outcome':'unknown'}
with receipt.open('x') as f:json.dump(record,f,indent=2);f.write('\n')
try:
    with (attempt/(stage+'.stdout.log')).open('xb') as out, (attempt/(stage+'.stderr.log')).open('xb') as err:
        result=subprocess.run(command,cwd=attempt,stdout=out,stderr=err)
    record.update(exit_code=result.returncode,outcome='terminal_observed')
except Exception as error:
    record['error']=type(error).__name__+': '+str(error)
    raise
finally:
    receipt.write_text(json.dumps(record,indent=2)+'\n')
print(json.dumps({'stage':stage,**record}))
raise SystemExit(result.returncode)
