"""Fake-Popen command delta only; no subprocess is ever launched."""
import ast
import copy
import hashlib
import json
import os
from pathlib import Path
from types import SimpleNamespace

H = Path(__file__).resolve().parent
P = Path('/workspace/control/.tmp/control-cm-segmented-20261125')
source = (P/'install_nativeui_fresh.py').read_bytes()
old = (P/'install_nativeui_fresh_d162_history.py').read_bytes()
head = (P/'run_headless_segmented.py').read_bytes()
head_old = (P/'run_headless_segmented_96f25_history.py').read_bytes()
sha = lambda b: hashlib.sha256(b).hexdigest()
assert sha(source) == 'f78f028fc89deed6af92eafb2928303e7f57b84e8be05fb82e9dbd15f2dda379'
assert sha(old) == 'd162c29e9a4c0a6ca92a5226878368505026b49f7378d6e6ac699c8845672be7'
assert sha(head) == 'b60cd2338ef64b6c328569b98c787f144457c30063f047a3ece308651d55fb2a'
assert sha(head_old) == '96f25ccc0f8a3938995d9ba1d89c04178e164d3ec8565f9772f47f652754c7cc'
a, b = ast.parse(source), ast.parse(old)
dump = lambda n: ast.dump(n, include_attributes=False)
def runtime(tree): return next(n for n in tree.body if isinstance(n, ast.ClassDef) and n.name == 'Runtime')
def command(tree): return next(n for n in runtime(tree).body if isinstance(n, ast.FunctionDef) and n.name == 'command')
fn = copy.deepcopy(command(a))
command(a).__dict__.update(copy.deepcopy(command(b).__dict__))
assert dump(a) == dump(b)
ha, hb = ast.parse(head), ast.parse(head_old)
ha.body[0] = hb.body[0]
assert dump(ha) == dump(hb)

class Proc:
    pid = 999999
    def __init__(self, owner, mode, stdout, stderr):
        self.owner=owner; self.mode=mode; self.stdout=stdout; self.stderr=stderr
    def wait(self, *args, **kwargs):
        assert not args and not kwargs
        self.owner.waits += 1
        self.stdout.write(b'partial-out' if self.mode == 'interrupt' else b'Success\n')
        self.stderr.write(b'partial-err' if self.mode == 'interrupt' else b'')
        if self.mode == 'interrupt': raise KeyboardInterrupt()
        return 7 if self.mode == 'nonzero' else 0
    def kill(self): self.owner.kills += 1; raise AssertionError('kill forbidden')
    def terminate(self): self.owner.kills += 1; raise AssertionError('terminate forbidden')
    def __enter__(self): raise AssertionError('process context manager forbidden')
    def __exit__(self, *args): raise AssertionError('process context manager forbidden')

class FakeSubprocess:
    def __init__(self, mode, out): self.mode=mode; self.out=out; self.calls=0; self.waits=0; self.kills=0
    def Popen(self, argv, **kwargs):
        self.calls += 1
        assert argv == ['fake-pm-no-execution']
        assert set(kwargs) == {'stdout','stderr','env'}
        assert kwargs['env'] == {'KEEP':'retained'}
        assert (self.out/'terminal-unknown.json').exists()
        assert not kwargs['stdout'].closed and not kwargs['stderr'].closed
        if self.mode == 'launch_error': raise OSError('synthetic launch failure')
        return Proc(self, self.mode, kwargs['stdout'], kwargs['stderr'])

class FakeSelf:
    def __init__(self, out): self.out=out; self.sequence=0
    def save(self, name, value):
        with (self.out/name).open('x') as f: json.dump(value, f)

case_root=H/'command-delta-cases-01'; case_root.mkdir(mode=0o700)
rows=[]
for mode in ('success','nonzero','interrupt','launch_error','existing_stdout'):
    out=case_root/mode; out.mkdir(mode=0o700)
    if mode == 'existing_stdout': (out/'terminal.stdout').write_bytes(b'original')
    proc=FakeSubprocess(mode,out)
    ns=dict(os=SimpleNamespace(environ={'KEEP':'retained','LD_LIBRARY_PATH':'discard','LD_PRELOAD':'discard'},fsync=os.fsync),subprocess=proc)
    exec(compile(ast.Module(body=[fn],type_ignores=[]), 'selected Runtime.command', 'exec'), ns)
    result=None; error=None
    try: result=ns['command'](FakeSelf(out),['fake-pm-no-execution'],'terminal.json')
    except BaseException as e: error=type(e).__name__
    checks=dict(no_kill=proc.kills==0,at_most_one_dispatch=proc.calls<=1)
    if mode in ('success','nonzero'):
        checks.update(return_code=result['exit_code']==(7 if mode=='nonzero' else 0),raw_stdout=(out/'terminal.stdout').read_bytes()==b'Success\n',raw_stderr=(out/'terminal.stderr').read_bytes()==b'',terminal_saved=(out/'terminal.json').exists(),one_wait=proc.waits==1,no_unknown_exit=not (out/'terminal-unknown-exit.json').exists())
    elif mode in ('interrupt','launch_error'):
        unknown=json.loads((out/'terminal-unknown-exit.json').read_text())
        checks.update(error_propagates=error==('KeyboardInterrupt' if mode=='interrupt' else 'OSError'),unknown_false=unknown['known'] is False,no_retry=unknown['retry_allowed'] is False,no_false_terminal=not (out/'terminal.json').exists(),one_dispatch=proc.calls==1)
        if mode=='interrupt': checks.update(partial_stdout=(out/'terminal.stdout').read_bytes()==b'partial-out',partial_stderr=(out/'terminal.stderr').read_bytes()==b'partial-err',one_wait=proc.waits==1)
    else:
        checks.update(existing_preserved=(out/'terminal.stdout').read_bytes()==b'original',no_dispatch=proc.calls==0,error=error=='FileExistsError')
    rows.append(dict(name=mode,passed=all(checks.values()),checks=checks))
result=dict(status='PASS' if all(r['passed'] for r in rows) else 'FAIL',source_sha256=sha(source),headless_sha256=sha(head),only_installer_command_changed=True,headless_only_module_docstring_changed=True,run_18_controls_rerun=False,parser_8_controls_rerun=False,tests=len(rows),passed=sum(r['passed'] for r in rows),controls=rows,actual_subprocesses=0,device_calls=False)
(H/'command-delta-result.json').write_text(json.dumps(result,indent=2)+'\n')
print(json.dumps(result,indent=2))
raise SystemExit(0 if result['status']=='PASS' else 1)
