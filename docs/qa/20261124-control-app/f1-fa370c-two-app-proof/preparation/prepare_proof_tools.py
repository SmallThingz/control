"""Relocate exact retained controls/reader; retain original outcomes and argv."""
from pathlib import Path
import ast, copy, hashlib, json, shutil, os

HERE=Path('/mnt/downloads/dev/ai/control/.tmp/f1-fa370c-proof-heis')
OUT=HERE/'replay-v1'
R8='/mnt/downloads/dev/ai/control/.worktree/plugin-final-rd/.tmp/gradle-home/caches/modules-2/files-2.1/com.android.tools.build/builder/9.5.0/a4c80a399819c3b217c52608a7d9efe96a1e937b/builder-9.5.0.jar'
JAVA='/home/a/.gradle/jdks/jetbrains_s_r_o_-21-amd64-linux.2/bin/java'
ANDROID='/home/a/.android/sdk/platforms/android-37.0/android.jar'

def sha(p):return hashlib.sha256(Path(p).read_bytes()).hexdigest()
def pin(p,h=None):
    p=Path(p);a=sha(p);assert h is None or a==h,(str(p),a,h)
    return dict(path=str(p),sha256=a,bytes=p.stat().st_size)
def read(p):return json.loads(Path(p).read_text())
def write(p,v):
    p=Path(p);p.parent.mkdir(parents=True,exist_ok=True)
    with p.open('x') as f:json.dump(v,f,indent=2);f.write('\n')

def main():
    os.umask(0o077);OUT.mkdir();(OUT/'typed/classes').mkdir(parents=True)
    manifest=read(HERE/'small-input-transfer-manifest.json')
    # Original transfer archive identity plus member checks bind all origins.
    pin(HERE/'small-input-transfer.tar.gz','72554265c41e4666fdc3fc5b0153dad681e9d32e2d3e305ec381a48507add964')
    import tarfile
    with tarfile.open(HERE/'small-input-transfer.tar.gz') as t:
        assert read(HERE/'small-input-transfer-manifest.json')==json.load(t.extractfile('transfer-manifest.json'))
    origins={}
    for relative,row in manifest.items():
        actual=pin(HERE/relative,row['sha256']);assert actual['bytes']==row['bytes']
        origins.setdefault(row['origin'],actual)
    known={
      '/home/agent/.gradle/caches/modules-2/files-2.1/com.android.tools.build/builder/9.5.0/a4c80a399819c3b217c52608a7d9efe96a1e937b/builder-9.5.0.jar':pin(R8,'9345243b3461be7aa4778d064689f279d7ec3133d79c98820e6516a4571a099b'),
      '/workspace/android-toolchain/sdk/platforms/android-37.0/android.jar':pin(ANDROID,'bf1b4387cc7ca94fc6ef684f040d9d16fbf16248e181819f020736ea2053f177')}
    origins.update(known)
    java=pin(JAVA,'4f2f0066d49b352d05a39a87221a5292f741e9aff59627b5f25ca364570a7d2d')
    adaptations={}
    for kind,relative,dest in [('api','typed/final-semantic/controls/validation.json','typed/final-f1/controls/validation.json'),('writer','typed/writer-control/validation.json','typed/writer-control/validation.json')]:
        source=HERE/'original-code'/relative;raw=read(source);adapted=copy.deepcopy(raw)
        for field in ('bindings','compiled_reader'):
            if field not in raw:continue
            adapted[field]={}
            for old,h in raw[field].items():
                row=origins[old];assert row['sha256']==h;pin(row['path'],h)
                adapted[field][row['path']]=h
            assert sorted(raw[field].values())==sorted(adapted[field].values())
        assert {k:v for k,v in raw.items() if k not in ('bindings','compiled_reader')}=={k:v for k,v in adapted.items() if k not in ('bindings','compiled_reader')}
        write(OUT/dest,adapted)
        adaptations[kind]=dict(original=pin(source),adapted=pin(OUT/dest),rerun=False,fields_changed=['bindings','compiled_reader'],historical_invocations_unchanged=True)
    retained=read(HERE/'original-code/typed/retained-reader.json');new=copy.deepcopy(retained)
    new['original_controls']=pin(OUT/'typed/final-f1/controls/validation.json')
    for row in new['classes']:
        src=origins[row['origin']];assert src['sha256']==row['sha256'] and src['bytes']==row['bytes']
        row['origin']=src['path'];shutil.copyfile(src['path'],OUT/'typed/classes'/row['name'])
    write(OUT/'typed/retained-reader.json',new)
    for name,h in [('review.py','5cac4d25d3a7af2b6d075852f3e9b4d161fe4c2f1a26eac444a0d63ee2ef4411'),('typed/omission_structure.py','e01acfde2e553e699d1eb3bc69c29e0fc8d31769e2053762ca5dd8321a129d89'),('typed/TypedRetrace.java','a3d9371961e97d214e8ef402face22041e9818a44e01eb6ec380ec59dbd895ef'),('run_stage.py',None)]:
        p=HERE/'original-code'/name;pin(p,h);shutil.copyfile(p,OUT/name)
    p=HERE/'original-code/typed/typed_review.py';pin(p,'3345a7adf55f1e24d6e6dd21e6f9a62dc54ba3fc27074934834f2eb3254d6442');raw=p.read_text();code=raw
    changes={
      "JAR = Path('/home/agent/.gradle/caches/modules-2/files-2.1/com.android.tools.build/builder/9.5.0/a4c80a399819c3b217c52608a7d9efe96a1e937b/builder-9.5.0.jar')":'JAR = Path('+repr(R8)+')',
      "JAVA = '/workspace/android-toolchain/jdk/bin/java'":'JAVA = '+repr(JAVA),
      "RETAINED_READER_MANIFEST_SHA = '9bf4bd866a16494e7c2cafa1b887cf57baf6ecacb3f7a8ee3cd6ca0bebc6881e'":'RETAINED_READER_MANIFEST_SHA = '+repr(sha(OUT/'typed/retained-reader.json'))}
    for a,b in changes.items():assert code.count(a)==1;code=code.replace(a,b)
    old_ast=ast.parse(raw);new_ast=ast.parse(code)
    assert [ast.dump(n) for n in old_ast.body if isinstance(n,(ast.FunctionDef,ast.ClassDef))]==[ast.dump(n) for n in new_ast.body if isinstance(n,(ast.FunctionDef,ast.ClassDef))]
    (OUT/'typed/typed_review.py').write_text(code)
    write(OUT/'proof-tool-path-adapter.json',dict(source=pin(__file__),retained_input_transfer=pin(HERE/'small-input-transfer.tar.gz'),controls=adaptations,origins=origins,typed_reader_manifest=dict(original=pin(HERE/'original-code/typed/retained-reader.json'),adapted=pin(OUT/'typed/retained-reader.json')),typed_source=dict(original=pin(p),adapted=pin(OUT/'typed/typed_review.py'),changes=changes,all_function_asts_unchanged=True),java=java,java_note='RD JBR21 launcher differs from historical cloud launcher SHA75fc4bd3b528a2058a94fa2249a620c73c0717d652e9a072be1e13ba2fcc10dc. Exact reader classes and R8 binary remain identical; explicit version check in run_typed remains. No reader compilation or control rerun.',compiled=False,controls_rerun=False,proof_executed=False))
    print(json.dumps(dict(prepared=str(OUT),typed=pin(OUT/'typed/typed_review.py'),adapter=pin(OUT/'proof-tool-path-adapter.json'),accepted=False)))

if __name__=='__main__':main()
