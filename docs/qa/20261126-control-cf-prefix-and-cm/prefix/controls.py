"""Focused real-prefix host execution with mocked native broker and child only.
No Android/target module is imported; fixtures are owned temporary public receipts.
"""
import hashlib
import importlib.util
import json
import os
from pathlib import Path
import tempfile
import time

ROOT = Path(__file__).resolve().parents[1]
SOURCE = ROOT / 'packet/host/root_public_prefix.py'
os.umask(0o077)
spec = importlib.util.spec_from_file_location('prefix_under_test', SOURCE)
p = importlib.util.module_from_spec(spec)
spec.loader.exec_module(p)
ACTOR = 'synthetic-root-owner'

def write(path, value):
    path.parent.mkdir(parents=True, exist_ok=True, mode=0o700)
    path.write_bytes(value if type(value) is bytes else (json.dumps(value)+'\n').encode())
    path.chmod(0o600)


def fixture(root):
    p.BASE = root
    p.STATE = root / 'runtime-03'
    p.CTX = p.STATE / 'cf76-normal-ui-visible-fields-01'
    p.STEP_FILE = root / 'host/run_step.py'
    p.PROFILE_FILE = root / 'profile.json'
    p.ROOT_ACTOR = ACTOR
    for d in (root / 'host', p.CTX, *(p.STATE / n for n in ('steps','exchanges','admissions'))):
        d.mkdir(parents=True, exist_ok=True, mode=0o700)
    write(p.STEP_FILE, (ROOT/'packet/host/run_step.py').read_bytes())
    write(p.PROFILE_FILE, (ROOT/'packet/profile.json').read_bytes())
    context = {}
    for name in ('before','guard','owned'):
        write(p.CTX/(name+'.json'), {'fixture':name})
        context[name] = hashlib.sha256((p.CTX/(name+'.json')).read_bytes()).hexdigest()
    image = 'a'*64
    write(p.CTX/'home-capture.json', {'exit_code':0,'sha256':image})
    return {'context':context,'actor':ACTOR,'expires_at':time.time()+120,
            'home_reviewed':True,'home_image_sha256':image}


def good_response(step):
    click = step.startswith('click-')
    absent = step=='baseline-undo'
    disabled = step=='baseline-apply'
    d = dict(operation='click' if click else 'readpublicstate',ok=True,found=not absent,
             enabled=not(absent or disabled),visible=not absent,actionable=not(absent or disabled),
             issued=click,unknown=False,cleaned=True)
    if not absent:
        target = 'Apply' if disabled else 'Cloudflare' if step.endswith('provider') else 'Settings'
        d.update(id=p.IDS[target],bounds=[50,320,500,380])
    return d


def write_result(step, context, response, *, eof=True, raw=True):
    sd=p.STATE/'steps'/step;ed=p.STATE/'exchanges'/step
    sd.mkdir(mode=0o700);ed.mkdir(mode=0o700)
    ch=p.digest(json.dumps(context,sort_keys=True,separators=(',',':')).encode())
    r={'step':step,'context_sha256':ch,'accepted':True,'post_guard_ok':True,
       'response':response,'business_state_verified':False}
    receipt=dict(source='cf-normal-ui-private-shell-v2-v1',terminal='accepted',dispatched=True,
        actual_exit_and_socket_eof=eof,raw_fully_retained=raw,accepted=True,retry_allowed=False)
    for file,value in [(sd/'result.json',r),(sd/'transport.json',dict(receipt=receipt,result=response)),
                        (ed/'receipt.json',receipt),(ed/'helper.result.json',response)]:write(file,value)
    return {'step':step,'status':'step_complete','response':response,
            'oauth_verified':False,'app_control_verified':False}


def case(name, change=None, fault=None, broker_fault=None, expected_calls=6, complete=False, native=False, clock_delta=0):
    with tempfile.TemporaryDirectory(prefix='prefix-',dir=ROOT/'controls') as tmp:
        config=fixture(Path(tmp));calls=[];events=[];leases=[]
        now=time.time()
        if change:change(config)
        def broker():
            events.append('broker')
            v={'actor':ACTOR,'expires_at':config['expires_at']}
            if broker_fault:v=broker_fault(v,len(calls),now)
            leases.append(v)
            return v
        def child(step,context,admission):
            assert events[-1]=='broker'
            assert step==p.STEPS[len(calls)] and step not in calls
            ad=json.loads(admission.read_text())
            assert ad['step']==step and ad['allowed'] is True and ad['profile_sha256']==p.PROFILE_SHA
            assert ad['context_sha256']==p.digest(json.dumps(context,sort_keys=True,separators=(',',':')).encode())
            events.append(step);calls.append(step)
            r=good_response(step);flags={}
            if fault:fault(step,r,flags)
            output=write_result(step,context,r,eof=flags.get('eof',True),raw=flags.get('raw',True))
            if flags.get('hold'):output['status']='diagnostic_hold'
            if flags.get('mismatch'):
                value=json.loads((p.STATE/'exchanges'/step/'helper.result.json').read_text())
                value['unknown']=True;write(p.STATE/'exchanges'/step/'helper.result.json',value)
            stdout=json.dumps(output).encode()
            if flags.get('malformed'):stdout=b'{bad'
            return flags.get('rc',0),stdout,b''
        saved_popen=p.subprocess.Popen
        if native:
            class NativeRead:
                returncode=0
                def __init__(self, argv, **kw):
                    assert argv==list(p.NATIVE_ARGV) and set(kw)=={'stdin','stdout','stderr'}
                def communicate(self, data):
                    assert json.loads(data)==p.NATIVE_READ
                    lease=broker()
                    value={'topics':[{'name':p.NATIVE_TOPIC,'id':p.NATIVE_TOPIC_ID,
                        'lease_owner':lease['actor'],'lease_expires_at':lease['expires_at']}],
                        'next_after':p.NATIVE_TOPIC,'default_ttl_seconds':86400}
                    return json.dumps(value).encode(),b''
            p.subprocess.Popen=NativeRead
        try:
            result=p.run(config,broker=p.native_broker_read if native else broker,
                         invoke=child,clock=lambda:now+clock_delta*len(calls))
        finally:
            p.subprocess.Popen=saved_popen
        assert len(calls)==expected_calls,(name,calls,result)
        assert (result['status']=='public_prefix_complete')==complete,(name,result)
        assert len(set(calls))==len(calls)
        assert all(events[i]=='broker' and events[i+1]==step for i,step in zip(range(0,len(calls)*2,2),calls))
        if complete:
            assert calls==list(p.STEPS) and result['post_provider_image_required'] is True
            assert len(list((p.STATE/'public-prefix').iterdir()))==14
        else:
            assert result['retry_allowed'] is False
        print('PASS '+name+' calls='+str(len(calls))+' status='+result['status'],flush=True)
        return {'name':name,'calls':len(calls),'status':result['status']}

results=[]
results.append(case('six_ordered_and_disabled_apply_absent_undo_are_valid',complete=True))
results.append(case('home_review_missing',change=lambda c:c.update(home_reviewed=False),expected_calls=0))
results.append(case('wrong_expected_actor',change=lambda c:c.update(actor='foreign'),expected_calls=0))
results.append(case('foreign_broker_owner',broker_fault=lambda v,i,n:dict(v,actor='foreign'),expected_calls=0))
results.append(case('missing_broker_owner',broker_fault=lambda v,i,n:None,expected_calls=0))
results.append(case('original_expiry_changed',broker_fault=lambda v,i,n:dict(v,expires_at=v['expires_at']+1),expected_calls=0))
results.append(case('expired_claim',change=lambda c:c.update(expires_at=time.time()-1),expected_calls=0))
results.append(case('reserve_below35',change=lambda c:c.update(expires_at=time.time()+34),expected_calls=0))
results.append(case('owner_lost_before_third',broker_fault=lambda v,i,n:dict(v,actor='foreign') if i==2 else v,expected_calls=2))
results.append(case('renewed_expiry_before_fourth_rejected',broker_fault=lambda v,i,n:dict(v,expires_at=v['expires_at']+60) if i==3 else v,expected_calls=3))
results.append(case('nonzero_terminal',fault=lambda s,r,f:f.update(rc=1) if s=='click-settings' else None,expected_calls=2))
results.append(case('diagnostic_hold_terminal',fault=lambda s,r,f:f.update(hold=True) if s=='baseline-apply' else None,expected_calls=3))
results.append(case('malformed_stdout',fault=lambda s,r,f:f.update(malformed=True) if s=='lookup-settings' else None,expected_calls=1))
results.append(case('unknown_response',fault=lambda s,r,f:r.update(unknown=True) if s=='click-settings' else None,expected_calls=2))
results.append(case('unactionable_provider_no_click',fault=lambda s,r,f:r.update(actionable=False) if s=='lookup-provider' else None,expected_calls=5))
results.append(case('apply_enabled_reject',fault=lambda s,r,f:r.update(enabled=True,actionable=True) if s=='baseline-apply' else None,expected_calls=3))
results.append(case('undo_present_reject',fault=lambda s,r,f:r.update(found=True) if s=='baseline-undo' else None,expected_calls=4))
results.append(case('missing_eof',fault=lambda s,r,f:f.update(eof=False) if s=='lookup-settings' else None,expected_calls=1))
results.append(case('missing_raw',fault=lambda s,r,f:f.update(raw=False) if s=='lookup-settings' else None,expected_calls=1))
results.append(case('original_helper_receipt_mismatch',fault=lambda s,r,f:f.update(mismatch=True) if s=='lookup-settings' else None,expected_calls=1))
for folder,leaf in [('steps','lookup-settings'),('exchanges','lookup-settings'),('admissions','lookup-settings.json')]:
    def preexisting(c,folder=folder,leaf=leaf):
        if folder=='admissions':write(p.STATE/folder/leaf,{'old':True})
        else:(p.STATE/folder/leaf).mkdir(mode=0o700)
    results.append(case('preexisting_'+folder,change=preexisting,expected_calls=0))

def larger_context(c):
    write(p.CTX/'before.json', {'public_fixture':'x'*20000})
    c['context']['before']=hashlib.sha256((p.CTX/'before.json').read_bytes()).hexdigest()
results.append(case('context_hash_stream_not_response_size_cap',change=larger_context,complete=True))
results.append(case('native_adapter_six_fresh_reads_with_exact_argv_stdin',native=True,complete=True))
results.append(case('remaining_time_drops_before_third',clock_delta=43,expected_calls=2))
# Native adapter schema rejects malformed/absent/multiple/wrong-topic replies before any child.
def native_case(name, mutate=None, raw=None, rc=0, errors=b'', accept=False):
    saved=p.subprocess.Popen
    value={'topics':[{'name':p.NATIVE_TOPIC,'id':p.NATIVE_TOPIC_ID,'lease_owner':ACTOR,
                     'lease_expires_at':time.time()+120}],
           'next_after':p.NATIVE_TOPIC,'default_ttl_seconds':86400}
    if mutate:mutate(value)
    payload=json.dumps(value).encode() if raw is None else raw
    calls=[]
    class NativeRead:
        returncode=rc
        def __init__(self, argv, **kw):
            assert argv==list(p.NATIVE_ARGV) and set(kw)=={'stdin','stdout','stderr'}
        def communicate(self,data):
            assert json.loads(data)==p.NATIVE_READ
            calls.append(True)
            return payload,errors
    p.subprocess.Popen=NativeRead
    try:
        try:
            v=p.native_broker_read()
            got=True
        except Exception:
            got=False
        assert got is accept,(name,got,accept)
        if got:assert v['actor']==ACTOR
    finally:p.subprocess.Popen=saved
    assert len(calls)==1
    results.append({'name':name,'native_reads':1,'expected':'accept' if accept else 'hold'})
    print('PASS '+name+' native_reads=1',flush=True)

native_case('native_single_exact_topic',accept=True)
native_case('native_null_lease',mutate=lambda d:d['topics'][0].update(lease_owner=None,lease_expires_at=None))
native_case('native_missing_lease',mutate=lambda d:d['topics'][0].pop('lease_owner'))
native_case('native_duplicate_topic',mutate=lambda d:d['topics'].append(dict(d['topics'][0])))
native_case('native_wrong_topic',mutate=lambda d:d['topics'][0].update(name='device/other'))
native_case('native_recreated_topic_id',mutate=lambda d:d['topics'][0].update(id='other'))
native_case('native_nonzero',rc=1)
native_case('native_stderr',errors=b'synthetic error')
native_case('native_duplicate_json_keys',raw=b'{"topics":[],"topics":[]}')
native_case('native_malformed',raw=b'{')
# Exact dispatch threshold:35 allowed, below35 rejected; no runtime deadline introduced.
p.check_lease({'actor':ACTOR,'expires_at':135.0},ACTOR,135.0,100.0)
try:
    p.check_lease({'actor':ACTOR,'expires_at':134.999},ACTOR,134.999,100.0)
    raise AssertionError('reserve accepted below35')
except p.Hold as e:assert str(e)=='RESERVE'
results.append({'name':'reserve_exact35_boundary','expected':'35 accepts;34.999 rejects'})
print('PASS reserve_exact35_boundary',flush=True)

print('RESULT '+json.dumps({'passed':len(results),'tests':'real prefix orchestration with mocked broker and child; no Android/RD execution','prefix_sha256':hashlib.sha256(SOURCE.read_bytes()).hexdigest(),'cases':results},sort_keys=True),flush=True)
