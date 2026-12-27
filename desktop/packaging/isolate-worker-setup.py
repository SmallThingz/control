#!/usr/bin/env python3
"""Install the worker drop-in fix without changing an active container."""
from pathlib import Path
import os, tempfile

SETUP = "ExecStartPre=%h/.local/bin/dc-container --setup-only"
SCOPED = ("ExecStartPre=/usr/bin/systemd-run --user --scope --collect --quiet "
          "--description=Control-container-setup -- %h/.local/bin/dc-container --setup-only")

def update(path):
    if path.is_symlink() or path.stat().st_uid != os.getuid():
        raise ValueError("expected a user-owned worker.conf")
    lines = path.read_text().splitlines()
    if lines.count(SCOPED)==1 and SETUP not in lines:
        return False
    if lines.count(SETUP)!=1 or SCOPED in lines:
        raise ValueError("unrecognized container setup command")
    lines[lines.index(SETUP)] = SCOPED
    with tempfile.NamedTemporaryFile(dir=path.parent, mode="w", delete=False) as f:
        f.write("\n".join(lines)+"\n")
    os.replace(f.name,path)
    return True

if __name__ == "__main__":
    import subprocess
    if update(Path.home()/".config/systemd/user/control.service.d/worker.conf"):
        subprocess.run(["systemctl","--user","daemon-reload"],check=True)
