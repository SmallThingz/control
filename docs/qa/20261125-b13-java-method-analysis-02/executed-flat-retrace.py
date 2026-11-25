from pathlib import Path
import hashlib,json,subprocess,os
B=Path('/mnt/downloads/dev/ai/control/.worktree/e4c20fb-final-rd/.tmp/usb-qa-e4-20261124')
O=B/'b13-java-sampling-02/planck-method-analysis-01'
E=Path('/mnt/downloads/dev/ai/control/.worktree/settings-status-qa-rd/.tmp/qa-build-settings-status-20261125')
meta=json.loads((E/'packet/r8-tool.json').read_bytes());J=Path(meta['builder_jar']['path']);JAVA=Path('/home/a/.gradle/jdks/jetbrains_s_r_o_-21-amd64-linux.2/bin/java');M=E.parents[1]/'app/build/outputs/mapping/uiQa/mapping.txt'
def desc(p):
 with p.open('rb') as f:sha=hashlib.file_digest(f,'sha256').hexdigest()
 return {'path':str(p),'bytes':p.stat().st_size,'sha256':sha}
assert desc(J)['sha256']=='9345243b3461be7aa4778d064689f279d7ec3133d79c98820e6516a4571a099b'
assert desc(JAVA)['sha256']=='4f2f0066d49b352d05a39a87221a5292f741e9aff59627b5f25ca364570a7d2d'
frames=['dev.aicore.app.phone.PhoneActivity.l0','dev.aicore.app.phone.PhoneActivity.D0','dev.aicore.app.phone.PhoneActivity.i','dev.aicore.app.phone.PhoneActivity.q0','of.run','la0.invoke','ph0.invoke','zr.run','p50.f','p50.onPreDraw','pg.n0','pg.v0','iz0.e']
inp=O/'retrace-input.txt'
inp.write_text(''.join('at '+name+'(Unknown Source)\n' for name in frames))
argv=[str(JAVA),'-cp',str(J),'com.android.tools.r8.retrace.Retrace',str(M),str(inp)]
(O/'retrace-dispatch.json').write_text(json.dumps({'argv':argv,'tool':desc(J),'java':desc(JAVA),'mapping':desc(M),'input':desc(inp),'no_line_numbers':'All alternatives retained; do not pick one alias from a merged frame','outcome':'unknown'},indent=2)+'\n')
scratch=O/'scratch';scratch.mkdir(mode=0o700)
with (O/'retrace.stdout').open('xb') as out,(O/'retrace.stderr').open('xb') as err:r=subprocess.run(argv,stdout=out,stderr=err,env=dict(os.environ,JAVA_TOOL_OPTIONS='-Djava.io.tmpdir='+str(scratch)))
result={'exit_code':r.returncode,'stdout':desc(O/'retrace.stdout'),'stderr':desc(O/'retrace.stderr')}
(O/'retrace-result.json').write_text(json.dumps(result,indent=2)+'\n')
print(json.dumps(result));print((O/'retrace.stdout').read_text()[:13000]);print((O/'retrace.stderr').read_text()[:1000])
