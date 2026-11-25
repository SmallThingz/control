#!/usr/bin/env python3
"""Exact two-method late-cleanup controls; preserve every earlier source/run binding."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import sys

OUT = Path(__file__).resolve().parent
OWNED = Path('/dev/shm/codex-outline-floating-20261125')
ROOT = OWNED / 'worktree'
RUNNER = ROOT / 'src/androidTest/java/smallthingz/ui/components/NativeOutlineFloatingRunner.java'
CONTRACT = ROOT / 'src/androidTest/java/smallthingz/ui/components/NativeOutlineFloatingContract.java'
OLD_RUNNER = OWNED / 'close-once-host-01/sources/NativeOutlineFloatingRunner.java'
OLD_RESULT = OWNED / 'close-once-host-01/result.json'
TEMPLATE = OUT / 'control-source.java'
JDK = Path('/workspace/android-toolchain/jdk')


def sha(data):
    return hashlib.sha256(data).hexdigest()


def describe(path):
    data=Path(path).read_bytes()
    return dict(path=str(path),bytes=len(data),sha256=sha(data))


def method(text,name):
    matches=list(re.finditer(r'^    private (?:void|Bundle|boolean) '+name+r'\([^)]*\) \{\n.*?^    \}\n',text,re.M|re.S))
    assert len(matches)==1,name
    return matches[0].group()


def main():
    p=argparse.ArgumentParser(description=__doc__)
    p.add_argument('--runner-sha256',required=True)
    args=p.parse_args()
    raw,contract,template=RUNNER.read_bytes(),CONTRACT.read_bytes(),TEMPLATE.read_bytes()
    if OUT!=OWNED/'late-debt-host-01' or sha(raw)!=args.runner_sha256:
        p.error('Wrong output or runner hash changed')
    old_raw,old_result_raw=OLD_RUNNER.read_bytes(),OLD_RESULT.read_bytes()
    old_result=json.loads(old_result_raw)
    assert old_result['summary']['tests']==old_result['summary']['passed']==8
    assert sha(old_raw)==old_result['runner_sha256_before']=='b4793ca0d90679f9e49ddbda9c3a4c637f27306707a73a0a1e6ffb6b8decfeca'
    text=raw.decode()
    assert method(text,'closeIfOwned')==method(old_raw.decode(),'closeIfOwned'),'Prior close-method body changed'
    selected={name:method(text,name) for name in ('recordOwnedCreation','cleanupState')}
    names=('owned','ownedTasks','closeRequestedTasks','cleanupTargets','destroyed','primary','primaryTask',
           'failure','consumed','proceed','rejectedCreations','unownedCreations','cleanupStarted',
           'cleanupUnresolved','fixturesStarted','fixturesCompleted','fixtureActive')
    fields={}
    for name in names:
        lines=re.findall(r'^    private [^=;\n]*\b'+name+r'\b(?:\s*=[^;\n]*)?;[^\n]*$',text,re.M)
        assert len(lines)==1 and ';' in lines[0],name
        fields[name]=lines[0]
    finish=method(text,'finishAfterCleanup')
    capture='runOnMainSync(() -> mainSnapshot.putAll(cleanupState(checked)));'
    assert finish.count(capture)==1
    assert finish.index(capture)<finish.index('receipt.putAll(mainSnapshot);')<finish.index('phase("outline_cleanup_terminal", receipt);')
    assert template.count(b'/*__FIELDS__*/')==template.count(b'/*__METHODS__*/')==1
    rendered=template.replace(b'/*__FIELDS__*/','\n'.join(fields.values()).encode()).replace(b'/*__METHODS__*/','\n'.join(selected.values()).encode())
    os.umask(0o077)
    for name in ('sources','classes','scratch'):(OUT/name).mkdir(exist_ok=False)
    (OUT/'sources/NativeOutlineFloatingRunner.java').write_bytes(raw)
    (OUT/'sources/NativeOutlineFloatingContract.java').write_bytes(contract)
    (OUT/'sources/LateDebtControl.java').write_bytes(rendered)
    env=os.environ.copy()
    for key in ('JAVA_TOOL_OPTIONS','_JAVA_OPTIONS','JDK_JAVA_OPTIONS','CLASSPATH'):env.pop(key,None)
    env.update(TMPDIR=str(OUT/'scratch'),TMP=str(OUT/'scratch'),TEMP=str(OUT/'scratch'),LC_ALL='C')
    result=dict(status='in_progress',runner=describe(RUNNER),runner_sha256_before=sha(raw),contract=describe(CONTRACT),
                template=describe(TEMPLATE),script=describe(Path(__file__)),prior_close_result=describe(OLD_RESULT),
                prior_close_method_byte_identical=True,previous_suites_rerun=False,
                extracted_methods={k:dict(bytes=len(v.encode()),sha256=sha(v.encode())) for k,v in selected.items()},
                extracted_fields=fields,final_capture_static_source_check=dict(call=capture,precedes_terminal_reporting=True,
                finish_method_sha256=sha(finish.encode()),executed=False),operations=[],focused_suite_runs=0,target_bytecode=17,
                tools=[describe(JDK/x) for x in ('bin/java','bin/javac','release')],android_runtime=False,device_calls=False,network=False,
                limits=['Only exact recordOwnedCreation and cleanupState bodies plus real field declarations are executed.',
                        'Activity, Bundle, SystemClock, requireMain, identity/fixture reporting and phase are doubles.',
                        'Real CountDownLatch is pre-released without waiting; prior target snapshots and late arrivals are arranged serially.',
                        'Final runOnMainSync capture order is checked in source only; Android dispatch, races, lifecycle, destruction and final reporting are not executed.',
                        'The earlier eight close controls remain bound to their original snapshot; unchanged method bytes are proved, not rerun.'])
    def save():(OUT/'result.json').write_text(json.dumps(result,indent=2)+'\n')
    def execute(label,command):
        with (OUT/(label+'.stdout.log')).open('xb') as stdout,(OUT/(label+'.stderr.log')).open('xb') as stderr:
            done=subprocess.run([str(a) for a in command],cwd=ROOT,env=env,stdout=stdout,stderr=stderr)
        result['operations'].append(dict(label=label,argv=[str(a) for a in command],exit_code=done.returncode,
                    stdout=describe(OUT/(label+'.stdout.log')),stderr=describe(OUT/(label+'.stderr.log'))))
        save();return done.returncode
    save()
    java=[JDK/'bin/java','-XX:-UsePerfData','-Xmx128m','-Djava.io.tmpdir='+str(OUT/'scratch')]
    code=execute('runtime-version',java+['-version'])
    if not code:code=execute('compile',[JDK/'bin/javac','-J-XX:-UsePerfData','-J-Djava.io.tmpdir='+str(OUT/'scratch'),'--release','17','-d',OUT/'classes',OUT/'sources/NativeOutlineFloatingContract.java',OUT/'sources/LateDebtControl.java'])
    if not code:
        result['focused_suite_runs']=1
        code=execute('controls',java+['-cp',OUT/'classes','smallthingz.ui.components.LateDebtControl'])
        rows=[json.loads(line) for line in (OUT/'controls.stdout.log').read_text().splitlines()]
        result['controls'],result['summary']=rows[:-1],rows[-1]
        if not rows[-1].get('summary') or rows[-1]['tests']!=rows[-1]['passed']:code=1
    result.update(status='PASS' if code==0 else 'FAIL',exit_code=code,runner_sha256_after=sha(RUNNER.read_bytes()),
                  runner_unchanged=RUNNER.read_bytes()==raw,contract_unchanged=CONTRACT.read_bytes()==contract,
                  template_unchanged=TEMPLATE.read_bytes()==template,prior_close_result_unchanged=OLD_RESULT.read_bytes()==old_result_raw)
    if not all(result[k] for k in ('runner_unchanged','contract_unchanged','template_unchanged','prior_close_result_unchanged')):
        result.update(status='FAIL',reason='source_or_prior_evidence_changed_during_run');code=1
    result['artifacts']=[describe(x) for x in sorted(OUT.rglob('*')) if x.is_file() and x.name!='result.json']
    save();print(json.dumps({'status':result['status'],'summary':result.get('summary'),'result':str(OUT/'result.json')}))
    return code


if __name__=='__main__':sys.exit(main())
