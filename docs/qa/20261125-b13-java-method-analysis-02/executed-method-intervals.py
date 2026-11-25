from pathlib import Path
import json,re,collections,hashlib
O=Path('/mnt/downloads/dev/ai/control/.worktree/e4c20fb-final-rd/.tmp/usb-qa-e4-20261124/b13-java-sampling-02/planck-method-analysis-01')
M=Path('/mnt/downloads/dev/ai/control/.worktree/settings-status-qa-rd/app/build/outputs/mapping/uiQa/mapping.txt')
d=json.loads((O/'rows.json').read_bytes());ss=d['slices'];byid={s['id']:s for s in ss};children=collections.defaultdict(list)
for s in ss:
 if s['parent_id'] is not None:children[s['parent_id']].append(s)
names={s['name'].split(': ',1)[0] for s in ss if s['name']};wanted={n.rsplit('.',1)[0] for n in names if '.' in n}
mapping={};lines=[];current=None
with M.open() as f:
 for number,line in enumerate(f,1):
  if not line.startswith((' ','#')) and ' -> ' in line and line.rstrip().endswith(':'):
   original,obf=line.rstrip()[:-1].split(' -> ',1);current=obf if obf in wanted else None
   if current:mapping[current]={'original':original,'methods':collections.defaultdict(list),'line':number}
  elif current and ' -> ' in line and '(' in line and not line.lstrip().startswith('#'):
   left,ob=line.strip().rsplit(' -> ',1);mapping[current]['methods'][ob].append({'line':number,'text':left})
def symbol(name):
 base=name.split(': ',1)[0];klass,method=base.rsplit('.',1)
 m=mapping.get(klass)
 if not m:return {'display':base,'mapping':None}
 entries=m['methods'].get(method,[])
 aliases=sorted(set(re.sub(r'^(?:[0-9]+:){2}','',x['text']).split('(',1)[0].split(' ')[-1] for x in entries))
 return {'display':m['original']+'.'+method,'class_mapping_line':m['line'],'aliases':aliases,'entries':entries}
symbols={n:symbol(n) for n in sorted({s['name'] for s in ss if s['name']})}
stats={};issues=[];self_values={}
for s in ss:
 if s['dur']<0:continue
 cs=children[s['id']];end=s['ts']+s['dur'];bad=[c['id'] for c in cs if c['dur']<0 or c['track_id']!=s['track_id'] or c['ts']<s['ts'] or c['ts']+c['dur']>end]
 if bad:issues.append({'id':s['id'],'invalid_children':bad});continue
 spans=sorted((c['ts'],c['ts']+c['dur']) for c in cs if c['dur']>0);covered=0;finish=s['ts']
 for a,b in spans:
  if b>finish:covered+=b-max(a,finish);finish=b
 own=s['dur']-covered;assert own>=0
 self_values[s['id']]=own
groups=collections.defaultdict(lambda:dict(count=0,inclusive_ns=0,self_ns=0,self_unknown_count=0,unfinished=0,ids=[]))
for s in ss:
 k=(s['track_id'],s['name']);g=groups[k];g['ids'].append(s['id'])
 if s['dur']<0:g['unfinished']+=1;continue
 g['count']+=1;g['inclusive_ns']+=s['dur']
 if s['id'] in self_values:g['self_ns']+=self_values[s['id']]
 else:g['self_unknown_count']+=1
rows=[]
for (track,name),g in groups.items():rows.append(dict(track_id=track,name=name,symbol=symbols.get(name),**g))
out={'scope':'sampled closed method wall intervals; not CPU shares or input/frame causal joins','unfinished_slice_ids':[s['id'] for s in ss if s['dur']<0],'self_interval_issues':issues,'groups':rows,'sampled_self_by_slice':self_values}
(O/'method-intervals.json').write_text(json.dumps(out,indent=2)+'\n')
(O/'mapping-selected.json').write_text(json.dumps({'mapping_sha256':'0a087099b9c58c6109a6721193a2e6603d72dd43d6ae9c795c5b1997f5190f0d','symbols':symbols},indent=2)+'\n')
main=[x for x in rows if x['track_id']==0]
def short(x):
 z={k:x[k] for k in ('name','count','unfinished')};z.update(inclusive_ms=x['inclusive_ns']/1e6,self_ms=x['self_ns']/1e6)
 m=x['symbol']
 if m and m.get('mapping',1) is not None:z['mapped_class']=m['display'];z['aliases']=m['aliases']
 return z
app=[x for x in main if x['symbol'] and x['symbol'].get('mapping',1) is not None]
print(json.dumps({'all':len(ss),'unfinished':len(out['unfinished_slice_ids']),'issues':issues,'main_finished':sum(s['dur']>=0 and s['track_id']==0 for s in ss),'main_unfinished':sum(s['dur']<0 and s['track_id']==0 for s in ss),'main_top_self':[short(x) for x in sorted(main,key=lambda x:x['self_ns'],reverse=True)[:18]],'main_app_top_inclusive':[short(x) for x in sorted(app,key=lambda x:x['inclusive_ns'],reverse=True)[:18]],'main_top_nonpoll_inclusive':[short(x) for x in sorted([x for x in main if not any(q in x['name'] for q in ('Looper','MessageQueue','ZygoteInit','ActivityThread.main','RuntimeInit','java.lang.reflect.Method.invoke'))],key=lambda x:x['inclusive_ns'],reverse=True)[:12]]},indent=2))
