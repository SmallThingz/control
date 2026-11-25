from pathlib import Path
import json,collections,hashlib,subprocess,os
B=Path('/mnt/downloads/dev/ai/control/.worktree/e4c20fb-final-rd/.tmp/usb-qa-e4-20261124')
O=B/'b13-java-sampling-02/planck-method-analysis-01';d=json.loads((O/'rows.json').read_bytes());by={s['id']:s for s in d['slices']}
def ancestors(s):
 a=[]
 while s['parent_id'] is not None:s=by[s['parent_id']];a.append(s)
 return a
selected=[174,300,646,1782,1867,2161]
for needle in ('pg.n0:','pg.v0:','PhoneActivity.i:','libcore.io.Linux.access:'):
 selected += [s['id'] for s in d['slices'] if s['track_id']==0 and needle in s['name']][:2]
lines=[];binding=[]
for sid in selected:
 chain=[by[sid]]+ancestors(by[sid]);lines.append('java.lang.RuntimeException: ART_SLICE_'+str(sid))
 lines += ['    at '+s['name'].split(': ',1)[0]+'(Unknown Source)' for s in chain];lines.append('')
 binding.append({'slice_id':sid,'chain_ids':[s['id'] for s in chain],'clock':'No external clock join','line_information':'absent; retain merged/synthetic ambiguity'})
inp=O/'actual-stack-input.txt';inp.write_text('\n'.join(lines)+'\n');(O/'actual-stack-binding.json').write_text(json.dumps(binding,indent=2)+'\n')
E=Path('/mnt/downloads/dev/ai/control/.worktree/settings-status-qa-rd/.tmp/qa-build-settings-status-20261125')
meta=json.loads((E/'packet/r8-tool.json').read_bytes());J=Path(meta['builder_jar']['path']);JAVA=Path('/home/a/.gradle/jdks/jetbrains_s_r_o_-21-amd64-linux.2/bin/java');M=E.parents[1]/'app/build/outputs/mapping/uiQa/mapping.txt'
argv=[str(JAVA),'-cp',str(J),'com.android.tools.r8.retrace.Retrace',str(M),str(inp)]
def desc(p):
 with p.open('rb') as f:sha=hashlib.file_digest(f,'sha256').hexdigest()
 return {'path':str(p),'bytes':p.stat().st_size,'sha256':sha}
(O/'actual-stack-retrace-dispatch.json').write_text(json.dumps({'argv':argv,'input':desc(inp),'no_pc_or_line_numbers':True,'mapping':desc(M),'jar':desc(J)},indent=2)+'\n')
with (O/'actual-stack-retrace.stdout').open('xb') as out,(O/'actual-stack-retrace.stderr').open('xb') as err:r=subprocess.run(argv,stdout=out,stderr=err,env=dict(os.environ,JAVA_TOOL_OPTIONS='-Djava.io.tmpdir='+str(O/'scratch')))
result={'exit_code':r.returncode,'stdout':desc(O/'actual-stack-retrace.stdout'),'stderr':desc(O/'actual-stack-retrace.stderr')}
(O/'actual-stack-retrace-result.json').write_text(json.dumps(result,indent=2)+'\n')
print(json.dumps(result))
text=(O/'actual-stack-retrace.stdout').read_text()
for block in text.split('java.lang.RuntimeException: ')[1:]:
 print('\n'.join(block.splitlines()[:8]))
rest=[]
for s in d['slices']:
 if s['track_id']!=0 or 'PhoneActivity.i:' not in s['name']:continue
 a=ancestors(s);rest.append({'id':s['id'],'duration_ms':s['dur']/1e6 if s['dur']>=0 else None,'render_ancestor':next((x['id'] for x in a if 'PhoneActivity.l0:' in x['name']),None),'merged_callback_ancestor':next((x['id'] for x in a if x['name']=='of.run: ()V'),None)})
print('BIND_CHAINS',json.dumps(rest))
access=[]
for s in d['slices']:
 if s['track_id']==0 and 'libcore.io.Linux.access:' in s['name']:
  a=ancestors(s);access.append({'id':s['id'],'ms':s['dur']/1e6,'relevant_ancestors':[x['name'] for x in a if any(t in x['name'] for t in ('ContextImpl','ContextWrapper','PhoneActivity','pg.','na.','RootShell'))]})
print('ACCESS',json.dumps(access))
(O/'binding-access-chains.json').write_text(json.dumps({'credential_bind_intervals':rest,'file_access_intervals':access},indent=2)+'\n')
