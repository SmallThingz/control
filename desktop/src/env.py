"""Manage workspaces on trusted SSH hosts. No model turns."""
import argparse, fcntl, json, os, re, shlex, shutil, subprocess, tempfile
from pathlib import Path


def check(ok, message):
    if not ok:
        raise SystemExit(message)


def ssh(w, cmd):
    host = w['host']
    check(re.fullmatch('[a-zA-Z0-9][a-zA-Z0-9._-]{0,62}', host), 'Invalid SSH alias')
    binary = Path('/usr/bin/ssh')
    if not binary.exists():
        binary = Path.home()/'.local/bin/ssh'
    return [str(binary), '-oBatchMode=yes', '-oStrictHostKeyChecking=yes',
            '-oForwardAgent=no', '-oClearAllForwardings=yes', '-oConnectTimeout=12',
            '--', host, shlex.join(cmd)]


def remote(name, w, args):
    prefix = ['podman','exec','-i','control-env-'+name] if w.get('container') else []
    return ssh(w, prefix + args)


def copy(src, dst, workers):
    def split(ref):
        n, sep, path = ref.partition(':')
        if not sep:
            return 'main', ref
        check(n in workers or n == 'main', 'Unknown endpoint')
        check(path.startswith('/'), 'Use absolute paths with named endpoints')
        return n, path
    a, src = split(src)
    b, dst = split(dst)
    check(a != b, 'Choose distinct endpoints')
    with tempfile.TemporaryDirectory() as d:
        path = Path(d)/'data'
        if a == 'main':
            path = Path(src)
            check(path.is_file(), 'Expected a regular file')
        else:
            with path.open('xb') as f:
                subprocess.run(remote(a, workers[a], ['sh','-ec',
                    'test -f "$1" && exec cat -- "$1"', 'read',src]), stdout=f, check=True)
        with path.open('rb') as f:
            if b == 'main':
                with tempfile.NamedTemporaryFile(dir=Path(dst).parent) as out:
                    shutil.copyfileobj(f,out)
                    out.flush()
                    os.link(out.name,dst)
            else:
                script = """umask 077
tmp=$(mktemp -- "$1.XXXXXXXX")
trap 'rm -f -- "$tmp"' EXIT
cat >"$tmp"
ln -T -- "$tmp" "$1"
"""
                subprocess.run(remote(b,workers[b],['sh','-ec',script,'write',dst]), stdin=f, check=True)


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument('--config',type=Path,required=True)
    sub = p.add_subparsers(dest='op',required=True)
    sub.add_parser('list')
    cp = sub.add_parser('cp',help='Copy one file across PCs using NAME:/path')
    cp.add_argument('source')
    cp.add_argument('destination')
    for op in ['add','create','exec','start','stop','delete','remove','status']:
        q = sub.add_parser(op)
        q.add_argument('name')
        if op in ('add','create'):
            q.add_argument('host',help='Trusted OpenSSH alias')
        if op == 'create':
            q.add_argument('image',help='Podman image with control, sleep and sh')
        if op == 'exec':
            q.add_argument('argv',nargs=argparse.REMAINDER)
        if op == 'delete':
            q.add_argument('--yes',required=True,action='store_true')
    args = p.parse_args()
    path = args.config.resolve(strict=True)
    op = args.op
    lock = path.with_suffix('.env.lock').open('a')
    if op in ('create','add','delete','remove'):
        fcntl.flock(lock,fcntl.LOCK_EX)
    original = path.read_bytes()
    cfg = json.loads(original)
    pcs = cfg.setdefault('pcs',{})
    workers = pcs.setdefault('workers',{})
    def save():
        check(path.read_bytes()==original, 'Config changed concurrently')
        with tempfile.NamedTemporaryFile(mode='w',dir=path.parent,delete=False) as f:
            json.dump(cfg,f,indent=2)
            f.write('\n')
            f.flush()
            os.fsync(f.fileno())
        os.replace(f.name,path)
        print('Saved. Restart Control to reload PCs.')
    if op == 'list':
        for n,w in workers.items():
            print(n,w['host'],w['slot'],'container' if w.get('container') else 'ssh')
        return
    if op == 'cp':
        return copy(args.source,args.destination,workers)
    n = args.name
    check(re.fullmatch('[a-z][a-z0-9-]{0,30}',n) and n not in ('main','dc-box'), 'Invalid PC name')
    box = 'control-env-'+n
    if op in ('create','add'):
        check(n not in workers,'PC already exists')
        check(pcs.get('enabled'), 'Enable pcs in Control first')
        slot = next((i for i in range(2,32) if i not in {v['slot'] for v in workers.values()}),None)
        check(slot,'No free PC slots')
        w = dict(host=args.host,slot=slot,container=op=='create')
        if op == 'create':
            check(re.fullmatch('[A-Za-z0-9][A-Za-z0-9._/:@-]*',args.image),'Invalid image')
            subprocess.run(ssh(w,['podman','create','--name',box,'--label','control.env='+n,
                '--entrypoint','sleep',args.image,'infinity']),check=True)
            workers[n] = w
            save()
            subprocess.run(ssh(w,['podman','start',box]),check=True)
        else:
            check(all(v.get('container') or v['host'].lower()!=args.host.lower()
                      for v in workers.values()),'Duplicate host')
        subprocess.run(remote(n,w,['control','pc-worker','--help']),check=True,stdout=subprocess.DEVNULL)
        if op == 'add':
            workers[n] = w
            save()
        return
    check(n in workers,'Unknown PC')
    w = workers[n]
    if op == 'exec':
        check(args.argv,'Command required')
        raise SystemExit(subprocess.call(remote(n,w,args.argv)))
    if op == 'status':
        return subprocess.run(remote(n,w,['uname','-sn']),check=True)
    if op == 'remove':
        check(not w.get('container'),'Use delete for managed containers')
    else:
        check(w.get('container'),'Only managed containers support lifecycle operations')
        owner = subprocess.check_output(ssh(w,['podman','inspect','--type','container',
            '--format','{{index .Config.Labels "control.env"}} {{.Id}}',box]),text=True).split()
        check(len(owner)==2 and owner[0]==n and re.fullmatch('[0-9a-f]{64}',owner[1]),'Container ownership mismatch')
        if op != 'delete':
            return subprocess.run(ssh(w,['podman',op,owner[1]]),check=True)
        subprocess.run(ssh(w,['podman','rm',owner[1]]),check=True)
    del workers[n]
    save()


if __name__ == '__main__':
    try:
        main()
    except (OSError,ValueError,subprocess.CalledProcessError) as e:
        raise SystemExit(str(e))
