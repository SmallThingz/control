"""Root-operated finite CPU diagnostic; never caps or stops the full workload."""
import hashlib, json, os, re, shlex, time, types
from pathlib import Path

BASE = Path('/mnt/downloads/dev/ai/control/.worktree/e4c20fb-final-rd/.tmp/usb-qa-e4-20261124')
WORK = BASE / 'active-lookup-profile-cpu-01'
OUT = BASE / 'lookup-cpu-profile-capture-02'
REMOTE = '/data/local/tmp/control-usb-lookup-cpu-e4-20261124-02'
ENGINE = 'f6f85f45fe94c493c2634990c8f60b4331051532acd99c1421e4c8607eb542e6'
QA = 'app.smallthingz.control.uiqa.cloud'
os.umask(0o077)
raw = (BASE/'usb-stage-install-f6f85f45.py').read_bytes()
assert hashlib.sha256(raw).hexdigest() == ENGINE
e = types.ModuleType('lookup_cpu_engine')
exec(compile(raw, str(BASE/'usb-stage-install-f6f85f45.py'), 'exec'), e.__dict__)
OUT.mkdir(mode=0o700, exist_ok=False)
def save(name, value): e.save(OUT, name, value)
save('source.json', {'sha256':hashlib.sha256(Path(__file__).read_bytes()).hexdigest(), 'bytes':Path(__file__).stat().st_size})
while not (WORK/'launch.terminal.json').exists():
    assert not (WORK/'terminal.json').exists(), 'workload_ended_before_launch'
    time.sleep(0.2)
launch = json.loads((WORK/'launch.terminal.json').read_text())
assert launch['exit_code'] == 0 and not launch['stderr']
assert not (WORK/'terminal.json').exists(), 'workload_already_terminal'
a = e.Adb()
baseline = json.loads((BASE/'active-lookup-profile-cpu-01-root-baseline.json').read_text())
assert e.identity(a) == baseline['public']['device']
def root(command): return e.checked(a, ['/vendor/xbin/su','-c',command])
assert root('/system/bin/id -u').strip() == '0'
assert e.package_identity(a,QA) == baseline['target']
e.QA=QA+'.test'
try: assert e.package_identity(a,e.QA) == baseline['observer']
finally: e.QA=QA
def policy():
    return {k:root('/system/bin/cat /proc/sys/kernel/'+v).strip() for k,v in [('max_sample_rate','perf_event_max_sample_rate'),('cpu_time_max_percent','perf_cpu_time_max_percent'),('mlock_kb','perf_event_mlock_kb')]}
before = policy(); save('policy-before.json',before)
assert before == {'max_sample_rate':'100000','cpu_time_max_percent':'25','mlock_kb':'516'}, 'sampling_policy_changed_before'
pid_text = root('/system/bin/pidof '+QA).strip()
assert re.fullmatch(r'[1-9][0-9]*',pid_text), 'qa_pid_not_unique'
pid = int(pid_text)
def target():
    cmdline = root('/system/bin/cat /proc/'+str(pid)+'/cmdline').rstrip('\0')
    status = root('/system/bin/cat /proc/'+str(pid)+'/status')
    uids = re.findall(r'^Uid:\s+(\d+)\s+(\d+)\s+(\d+)\s+(\d+)\s*$',status,re.M)
    assert cmdline == QA and uids == [('11519',)*4], 'target_identity_changed'
    stat = root('/system/bin/cat /proc/'+str(pid)+'/stat')
    assert stat.startswith(str(pid)+' (') and ') ' in stat
    fields = stat.rsplit(') ',1)[1].split()
    return {'pid':pid,'uid':11519,'cmdline':cmdline,'start_ticks':int(fields[19]),'device':baseline['public']['device']}
t = target(); save('target-before.json',t)
save('mkdir.unknown.json', {'directory':REMOTE,'retry_allowed':False})
r=a.shell(['/vendor/xbin/su','-c','umask 077; /system/bin/mkdir '+shlex.quote(REMOTE)])
save('mkdir.terminal.json',{'exit_code':r['exit_code'],'stdout':r['stdout'].decode(),'stderr':r['stderr'].decode()})
assert r['exit_code']==0 and not r['stderr']
assert root('/system/bin/stat -c %u:%a:%F '+shlex.quote(REMOTE)).strip()=='0:700:directory'
save('simpleperf-binary.json', {'sha256_line':root('/system/bin/sha256sum /system/bin/simpleperf').strip()})
assert target()==t and not (WORK/'terminal.json').exists()
argv=['/system/bin/simpleperf','record','-p',str(pid),'-f','400','-e','cpu-cycles:u','--call-graph','dwarf,8192','-m','8','--cpu-percent','25','--duration','15','--no-dump-kernel-symbols','--no-cut-samples','--no-callchain-joiner','-o',REMOTE+'/perf.data']
guard='s=$(/system/bin/cat /proc/'+str(pid)+'/stat) && r=${s##*) } && set -- $r && shift 19 && test "$1" = '+str(t['start_ticks'])+' && test "$(/system/bin/cat /proc/'+str(pid)+'/cmdline | /system/bin/tr -d \'\\000\')" = '+shlex.quote(QA)+' && exec '+shlex.join(argv)
save('record.unknown.json',{'argv':argv,'guarded_root_command':guard,'target':t,'host_wall_ns':time.time_ns(),'profile_seconds':15,'test_runtime_cap':None,'performance_acceptance':False,'retry_allowed':False})
try:
    with (OUT/'record.stdout').open('xb') as stdout, (OUT/'record.stderr').open('xb') as stderr:
        result=a.shell(['/vendor/xbin/su','-c',guard],sinks=(stdout.write,stderr.write))
        for stream in (stdout,stderr): stream.flush(); os.fsync(stream.fileno())
    save('record.terminal.json',{'exit_code':result['exit_code'],'stdout_bytes':(OUT/'record.stdout').stat().st_size,'stderr_bytes':(OUT/'record.stderr').stat().st_size})
finally:
    after=policy();save('policy-after.json',after)
    save('policy-preservation.json',{'unchanged':after==before,'original':before,'observed':after})
    if after != before:
        assert after==dict(before,max_sample_rate='5000'), 'unexpected_policy_change_no_restore'
        fresh=policy();save('policy-pre-restore.json',fresh);assert fresh==after
        command='/system/bin/printf "100000\\n" > /proc/sys/kernel/perf_event_max_sample_rate'
        save('policy-restore.unknown.json',{'command':command,'expected_before':after,'expected_after':before,'retry_allowed':False})
        restored=a.shell(['/vendor/xbin/su','-c',command])
        save('policy-restore.terminal.json',{'exit_code':restored['exit_code'],'stdout':restored['stdout'].decode(),'stderr':restored['stderr'].decode()})
        assert restored['exit_code']==0 and not restored['stderr']
    restored=policy();save('policy-restored.json',restored);assert restored==before
assert result['exit_code']==0, 'record_failed_retained'
save('target-after.json',target());assert target()==t
meta=root('/system/bin/stat -c %s '+shlex.quote(REMOTE+'/perf.data')).strip()
sha=root('/system/bin/sha256sum '+shlex.quote(REMOTE+'/perf.data')).split()[0]
assert meta.isdecimal() and re.fullmatch('[0-9a-f]{64}',sha)
with (OUT/'perf.data').open('xb') as stream:
    transferred=a.shell(['/vendor/xbin/su','-c','/system/bin/cat '+shlex.quote(REMOTE+'/perf.data')],sinks=(stream.write,lambda b: (_ for _ in ()).throw(ValueError('transfer_stderr'))))
    stream.flush();os.fsync(stream.fileno())
actual=(OUT/'perf.data').read_bytes();assert transferred['exit_code']==0 and len(actual)==int(meta) and hashlib.sha256(actual).hexdigest()==sha
save('artifact.json',{'bytes':len(actual),'sha256':sha,'phone_path':REMOTE+'/perf.data','rd_path':str(OUT/'perf.data')})
print(json.dumps({'status':'finite_profile_captured','bytes':len(actual),'sha256':sha,'full_workload_continues':not (WORK/'terminal.json').exists(),'performance_acceptance':False}),flush=True)
