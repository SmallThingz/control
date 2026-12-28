from pathlib import Path
import json, subprocess, sys, tempfile, unittest


class TestEnv(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        self.config = self.root/'config.json'
        self.config.write_text('{"pcs":{"enabled":true},"keep":1}')
        ssh = self.root/'.local/bin/ssh'
        ssh.parent.mkdir(parents=True)
        ssh.write_text("""#!/bin/bash
set -eu
cmd=${!#}
case "$cmd" in
  "podman inspect "*) echo controltest $(printf 'a%.0s' {1..64});;
  "podman exec -i control-env-controltest "*) exit 0;;
  "podman "*|"control pc-worker --help") exit 0;;
  *) exec sh -c "$cmd";;
esac
""")
        ssh.chmod(0o700)
        (self.root/"env.py").write_text(Path(__file__).with_name("env.py").read_text().replace("/usr/bin/ssh",str(ssh)))

    def cli(self,*args,ok=True):
        r = subprocess.run([sys.executable,'-I',str(self.root/"env.py"),
            '--config',str(self.config),*args],env={'HOME':str(self.root),'PATH':'/usr/bin:/bin'},
            capture_output=True)
        self.assertEqual(r.returncode==0,ok,r.stderr)
        return r.stdout

    def test_lifecycle(self):
        self.cli('create','controltest','host','example/image')
        self.cli('stop','controltest')
        self.cli('start','controltest')
        self.cli('delete','controltest',ok=False)
        self.cli('delete','controltest','--yes')
        self.assertEqual(self.cli('list'),b'')
        self.assertEqual(json.loads(self.config.read_text())['keep'],1)

    def test_transfer(self):
        self.cli('add','alpha','one')
        self.cli('add','beta','two')
        self.cli('add','main','three',ok=False)
        self.cli('add','gamma','two',ok=False)
        self.assertEqual(self.cli('exec','alpha','printf','%s','a b; false'),b'a b; false')
        a,b,c,d = [str(self.root/s) for s in ('source','a file','other','out')]
        Path(a).write_bytes(bytes(range(256)))
        self.cli('cp',a,'alpha:'+b)
        self.cli('cp',a,'alpha:'+b,ok=False)
        self.cli('cp','alpha:'+b,'beta:'+c)
        self.cli('cp','beta:'+c,d)
        self.assertEqual(Path(a).read_bytes(),Path(d).read_bytes())
        self.cli('remove','alpha')
        self.cli('status','alpha',ok=False)


if __name__ == '__main__':
    unittest.main()
