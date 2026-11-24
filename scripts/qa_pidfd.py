"""Pidfd compatibility for root-operated QA, including Termux Python.

Prefer Python's APIs; when missing, bind Android libc.so's exported functions.
The installed NDK 29 sys/pidfd.h declares both exports from Android API 31:
  int pidfd_open(pid_t, unsigned int);
  int pidfd_send_signal(int, int, siginfo_t*, unsigned int);
No syscall numbers, numeric-PID signal fallback, retries, or import-time probes.

This is transport, not ownership admission. Before opening, the caller must
obtain the exact owned PID (never select a process by name). Before a nonzero
signal it must validate that process's UID/executable/unique invocation and keep
the same fd until cleanup. Close with os.close; wait with select/poll. Protecting
PID 21768 here supplements, rather than replaces, the caller's identity checks.
Only flags=0 and siginfo=None are supported, preserving single-process scope.
"""

import ctypes
import errno
import operator
import os
import signal
import sys


PROTECTED_PID = 21768
_INT_MAX = (1 << 31) - 1
_LIBC = None
_FUNCTIONS = {}
_SIGNATURES = {
    "pidfd_open": [ctypes.c_int, ctypes.c_uint],
    "pidfd_send_signal": [ctypes.c_int, ctypes.c_int, ctypes.c_void_p, ctypes.c_uint],
}


def _integer(value, minimum, maximum, name):
    value = operator.index(value)
    if not minimum <= value <= maximum:
        raise ValueError(name + " outside supported range")
    return value


def _libc_function(name):
    global _LIBC
    if name in _FUNCTIONS:
        return _FUNCTIONS[name]
    if sys.platform not in ("linux", "android"):
        raise NotImplementedError("Android libc pidfd fallback requires Linux/Android")
    try:
        if _LIBC is None:
            _LIBC = ctypes.CDLL("libc.so", use_errno=True)
        function = getattr(_LIBC, name)
    except (OSError, AttributeError):
        raise NotImplementedError("Required Android libc pidfd export unavailable: " + name) from None
    function.argtypes = _SIGNATURES[name]
    function.restype = ctypes.c_int
    _FUNCTIONS[name] = function
    return function


def require_available():
    """Resolve missing APIs before launching work; opens/signals no process."""
    if not callable(getattr(os, "pidfd_open", None)):
        _libc_function("pidfd_open")
    if not callable(getattr(signal, "pidfd_send_signal", None)):
        _libc_function("pidfd_send_signal")


def _call(function, *args):
    ctypes.set_errno(0)
    result = function(*args)
    if result == -1:
        number = ctypes.get_errno() or errno.EIO
        # OSError selects ProcessLookupError/PermissionError for ESRCH/EPERM.
        raise OSError(number, os.strerror(number))
    return result


def pidfd_open(pid, flags=0):
    """Return a CLOEXEC pidfd; caller owns it and must close it exactly once."""
    pid = _integer(pid, 2, _INT_MAX, "pid")
    if pid == PROTECTED_PID:
        raise ValueError("protected PID")
    flags = _integer(flags, 0, 0, "flags")
    native = getattr(os, "pidfd_open", None)
    if callable(native):
        return native(pid, flags)
    return _call(_libc_function("pidfd_open"), pid, flags)


def pidfd_send_signal(pidfd, sig, siginfo=None, flags=0):
    """Signal only the supplied pidfd; sig=0 is a non-mutating permission probe."""
    pidfd = _integer(pidfd, 0, _INT_MAX, "pidfd")
    sig = _integer(sig, 0, signal.NSIG - 1, "signal")
    if siginfo is not None:
        raise ValueError("siginfo must be None")
    flags = _integer(flags, 0, 0, "flags")
    native = getattr(signal, "pidfd_send_signal", None)
    if callable(native):
        native(pidfd, sig, None, flags)
    else:
        _call(_libc_function("pidfd_send_signal"), pidfd, sig, None, flags)
