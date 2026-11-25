"""Archive named completed host receipts only. No device, SQL or controller import."""
from pathlib import Path
import base64, datetime, gzip, hashlib, io, json, os, subprocess, tarfile

B=Path('/mnt/downloads/dev/ai/control/.worktree/e4c20fb-final-rd/.tmp/usb-qa-e4-20261124')
P=Path('/mnt/downloads/control-native-753-v5-root-stage-20261125-02')
T=B/'native-cpu-753-normal-trace-v5-01'
N=B/'native-cpu-753-normal-navigation-v5-01'
OUT=Path('/mnt/downloads/dev/ai/control/.tmp/native-753-v5-actual-archive-pascal-20261125')
OUT.mkdir(mode=0o700,exist_ok=False)
def sha(b):return hashlib.sha256(b).hexdigest()
def read(p):
    p=Path(p);a=p.stat();b=p.read_bytes();z=p.stat()
    assert (a.st_dev,a.st_ino,a.st_size,a.st_mtime_ns)==(z.st_dev,z.st_ino,z.st_size,z.st_mtime_ns)
    return b,{'original_path':str(p),'bytes':len(b),'sha256':sha(b),'unchanged_during_read':True}
files={};rows={}
def add(name,p):
    assert name not in files
    b,r=read(p);files[name]=b;rows[name]=r
def obj(p):return json.loads(Path(p).read_text())
for name in ['actual-binding.json','manifest.json','fresh-binding-01/identity.json','fresh-binding-01/root-fit-review.json','fresh-binding-01/prior-completion-and-fresh-support.json','root-attestation-01/root-journal.json','root-attestation-01/root-postchecks.json','root-attestation-01/manual-fit-and-navigation.json']:
    add('stage02/'+name,P/name)
expected={
 'actual-binding.json':'92f5ecb000071d5bb4666e5f768e35c2c867e9bc708fbf39ecc904488d7ef2e5',
 'root-attestation-01/root-journal.json':'159259b25c94f24dd635d5de84a713797675b766200157506c39f2bf34666615',
 'root-attestation-01/root-postchecks.json':'ccfed8bf281e2b7260bfa21b50a2987325bd36f08f8d78e257db775eac96542a',
 'root-attestation-01/manual-fit-and-navigation.json':'d933f787c18600183606eb8c74c02116ab79a04405f6d799a6ab1771e01d9fef'}
for name,h in expected.items():assert rows['stage02/'+name]['sha256']==h
phases=['enable-stage','ready','native-enable','native-ready','start','process-before','process-after','stop','restore','native-stop','native-stop-check','native-init-stop','native-stop-check-1','native-property-restore','restore-check','export']
for p in sorted(T.glob('*.json')):add('lifecycle/'+p.name,p)
for phase in phases:
    for p in sorted((T/phase).glob('*.json')):add('lifecycle/'+phase+'/'+p.name,p)
for rel in ['enable-stage/config.pbtxt','native-ready/native-ready-query-query.stdout','start/fresh-readiness-query.stdout','start/start.stdout','start/start.stderr']:
    add('lifecycle/'+rel,T/rel)
for p in sorted(N.rglob('*.json')):add('navigation/'+p.relative_to(N).as_posix(),p)
for phase in ['1-settings','1-back','2-settings','2-back']:
    for name in ['input.stdout','input.stderr','uptime-before.stdout','uptime-after.stdout']:
        add('navigation/'+phase+'/'+name,N/phase/name)
fitdirs=['normal-fit-01','fresh-home-view-01','settings-click-01','settings-view-01','back-home-01','home-return-view-01','owned-close-01']
for short in fitdirs:
    d=B/('srgb753-pascal-observer06-'+short)
    for p in sorted(d.glob('*.json')):add('fit/'+short+'/'+p.name,p)
    for p in sorted(d.glob('*.stderr')):add('fit/'+short+'/'+p.name,p)
for rel in ['normal-fit-01/launch.stdout','normal-fit-01/probe.stdout','owned-close-01/remove.stdout','settings-click-01/input.stdout','back-home-01/back.stdout']:
    short,name=rel.split('/');add('fit/'+rel,B/('srgb753-pascal-observer06-'+short)/name)

binding=obj(P/'actual-binding.json');journal=obj(P/'root-attestation-01/root-journal.json');post=obj(P/'root-attestation-01/root-postchecks.json');visual=obj(P/'root-attestation-01/manual-fit-and-navigation.json')
assert len(post['checks'])==14 and all(v is True for v in post['checks'].values())
assert post['raw_qa_registry_sha256_equal'] is False and post['raw_whole_dump_preservation_claimed'] is False
assert binding['target']['pid']==12032 and binding['target']['uid']==11519 and binding['target']['start_ticks']==94074685
assert obj(T/'binding.json')==binding
assert obj(T/'stop/result.json')=={'owned_capture_pid':13955,'owned_capture_process_end':'absent','capture_sessions_remaining':0}
assert obj(T/'native-stop-check/result.json')['stopped_and_normalized'] is False
assert obj(T/'native-init-stop/result.json')['init_stop_terminal'] is True
assert obj(T/'native-stop-check-1/result.json')['stopped_and_normalized'] is True
restored=obj(T/'restore-check/result.json');assert restored['restoration_confirmed'] and restored['native_lifecycle_complete']
assert restored['native_restoration']['properties_exact'] and restored['native_restoration']['service_state_byte_equal']
assert obj(T/'process-before/processes.json')==obj(T/'process-after/processes.json')
assert obj(N/'result.json')['actions']==4 and obj(N/'result.json')['terminal']
for phase in ['1-settings','1-back','2-settings','2-back']:
    x=obj(N/phase/'input.terminal.json');assert x['exit_code']==0 and x['drained']
    assert not (N/phase/'input.stderr').read_bytes()
close=B/'srgb753-pascal-observer06-owned-close-01'
assert obj(close/'closed.json')['task']==37365
assert obj(close/'remove.terminal.json')['exit_code']==0 and obj(close/'remove.terminal.json')['drained']
assert obj(close/'after.json')['focus']==post['focus_restored']
for key in ['before','after','native_restore']:
    _,r=read(post[key]['path']);assert r['sha256']==post[key]['sha256'] and r['bytes']==post[key]['bytes']

references={}
def reference(name,descriptor):
    _,r=read(descriptor['path']);assert r['sha256']==descriptor['sha256']
    if 'bytes' in descriptor:assert r['bytes']==descriptor['bytes']
    references[name]=dict(r,retained_on_RD=True,copied_into_archive=False)
export=obj(T/'export/result.json');reference('trace',export['trace']);assert references['trace']['bytes']==6320232
assert references['trace']['sha256']=='2cf7ae6c604327f35c687b0a098b16a02d8c3d41e1c35e5b38a29403362c5d68'
for name,desc in visual['images'].items():reference('image/'+name,desc)
assert len(visual['images'])==8 and all(v['root_individually_viewed'] for v in visual['images'].values())
producer=obj(P/'manifest.json');producerrows=producer.get('files',producer.get('entries'))
if isinstance(producerrows,dict):iterator=[dict(v,path=k) for k,v in producerrows.items()]
else:iterator=producerrows
for entry in iterator:reference('producer/'+entry['path'],dict(entry,path=str(P/entry['path'])))
pending=(P/'native-cpu-753-v5.pending.pbtxt').read_bytes();actual=(T/'enable-stage/config.pbtxt').read_bytes()
assert pending.replace(b'__FRESH_QA_TGID__',b'12032')==actual

proc=subprocess.run(['/home/a/.local/bin/agent-topics','--actor','6b05d42f-8880-83ec-a450-8c63eee810ad'],input=json.dumps({'action':'read','topic':'device/phone','after':25570,'limit':1}),text=True,capture_output=True)
assert proc.returncode==0
topic=json.loads(proc.stdout);assert len(topic['messages'])==1 and topic['messages'][0]['id']==25571
msg=topic['messages'][0];assert 'ACTUAL USB RETURN' in msg['text'] and 'INVALID_ARGUMENT' in msg['text']
files['coordination/actual-return-25571.json']=(json.dumps(msg,indent=2)+'\n').encode()
references['actual_return']={'origin':'agent-topics device/phone','message_id':25571,'exact_message_object_retained':True,'raw_lease_release_reply_available':False,'release_error_source':'root explicit return message; not a successful released=true receipt'}
for name,row in rows.items():assert read(row['original_path'])[1]['sha256']==row['sha256']
checks={'binding_and_four_supplied_root_hashes_match':True,'exact_lifecycle_stop_and_zero_sessions':True,'native_normalization_insufficient_retained':True,'one_owned_init_stop_receipt_retained':True,'properties_and_service_state_exact':True,'before_after_process_identities_equal':True,'four_input_commands_exit0_drained':True,'exact_owned_closure_exit0_drained':True,'fourteen_semantic_endpoint_checks_true':True,'raw_registry_hash_not_equal_retained':True,'eight_image_hashes_and_trace_hash_observed':True,'all_source_packet_payloads_hash_verified':True,'actual_config_only_fresh_PID_substitution':True,'actual_return_message_and_expired_release_distinguished':True,'all_selected_originals_unchanged_after_capture':True}
index={'schema':1,'captured_utc':datetime.datetime.now(datetime.timezone.utc).isoformat(),'source_commit':binding['app_source_commit'],'library_commit':binding['library_commit'],'signed_apk_sha256':binding['target']['apk_sha256'],'source_roots':{'stage02':str(P),'lifecycle':str(T),'navigation':str(N),'B':str(B)},'files':rows,'large_and_source_references':references,'checks':checks,'check_count':len(checks),'device_calls':False,'SQL_or_trace_analysis':False,'tests_rerun':False,'performance_acceptance':False,'sampling_capability_assessed':False}
files['capture-index.json']=(json.dumps(index,indent=2,sort_keys=True)+'\n').encode()
index_files={name:{'bytes':len(b),'sha256':sha(b)} for name,b in sorted(files.items())}
files['transfer-manifest.json']=(json.dumps(index_files,indent=2,sort_keys=True)+'\n').encode()
target=OUT/'compact-receipts.tar.gz'
with target.open('xb') as raw,gzip.GzipFile(fileobj=raw,mode='wb',mtime=0,filename='') as gz,tarfile.open(fileobj=gz,mode='w|') as tar:
    for name,b in sorted(files.items()):
        m=tarfile.TarInfo(name);m.size=len(b);m.mode=0o444;m.mtime=0;tar.addfile(m,io.BytesIO(b))
receipt={'path':str(target),'bytes':target.stat().st_size,'sha256':sha(target.read_bytes()),'members':len(files),'expanded_bytes':sum(map(len,files.values())),'checks':checks,'capture_index_sha256':sha(files['capture-index.json']),'transfer_manifest_sha256':sha(files['transfer-manifest.json']),'archive_contains_no_trace_images_APKs_JARs':True}
with (OUT/'capture-receipt.json').open('x') as f:json.dump(receipt,f,indent=2);f.write('\n')
print(json.dumps(receipt))
