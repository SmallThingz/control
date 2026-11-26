"""Host-only audit boundary for this proposal/controls; no process or device use."""
import os
from pathlib import Path
import sys


def install(write_root):
    root = Path(write_root).resolve()
    counts = {'forbidden_events_blocked': 0}

    def audit(event, args):
        forbidden = (event.startswith(('socket.', 'subprocess.', 'pty.', 'ctypes.'))
                     or event in ('os.system', 'os.fork', 'os.forkpty', 'os.posix_spawn',
                                  'os.exec', 'os.startfile'))
        if event == 'open' and args and isinstance(args[0], (str, bytes, os.PathLike)):
            path = Path(os.fsdecode(args[0])).absolute()
            if path == Path('/dev') or Path('/dev') in path.parents:
                forbidden = True
            mode = args[1] if len(args) > 1 else None
            flags = args[2] if len(args) > 2 else 0
            writing = (isinstance(mode, str) and any(c in mode for c in 'wax+')) or (
                isinstance(flags, int) and flags & (os.O_WRONLY | os.O_RDWR | os.O_CREAT | os.O_TRUNC))
            if writing and not path.resolve().is_relative_to(root):
                forbidden = True
        if event in ('os.remove', 'os.rmdir', 'os.mkdir', 'os.rename', 'os.chmod'):
            for value in args[:2] if event == 'os.rename' else args[:1]:
                if isinstance(value, (str, bytes, os.PathLike)) and not Path(os.fsdecode(value)).resolve().is_relative_to(root):
                    forbidden = True
        if forbidden:
            counts['forbidden_events_blocked'] += 1
            raise PermissionError('offline proposal forbids ' + event)

    sys.addaudithook(audit)
    return counts
