"""Offline only: no real pidfd is opened and no real signal is sent."""

import ctypes
import errno
import signal
import unittest
from unittest.mock import Mock, patch

import qa_pidfd as pidfd


class PidfdTests(unittest.TestCase):
    def setUp(self):
        self.open = Mock(return_value=41)
        self.send = Mock(return_value=0)
        self.libc = Mock(pidfd_open=self.open, pidfd_send_signal=self.send)
        self.stack = []
        for target, name, value in (
            (pidfd.os, "pidfd_open", None),
            (pidfd.signal, "pidfd_send_signal", None),
            (pidfd.os, "kill", Mock(side_effect=AssertionError("numeric PID signalling forbidden"))),
            (pidfd, "_LIBC", None), (pidfd, "_FUNCTIONS", {}),
            (pidfd.sys, "platform", "linux"),
        ):
            patcher = patch.object(target, name, value, create=True)
            patcher.start()
            self.addCleanup(patcher.stop)
        self.loader = patch.object(pidfd.ctypes, "CDLL", return_value=self.libc).start()
        self.addCleanup(patch.stopall)

    def test_libc_signatures_and_resolve_only_preflight(self):
        pidfd.require_available()
        self.loader.assert_called_once_with("libc.so", use_errno=True)
        self.assertEqual(self.open.argtypes, [ctypes.c_int, ctypes.c_uint])
        self.assertEqual(self.send.argtypes, [ctypes.c_int, ctypes.c_int, ctypes.c_void_p, ctypes.c_uint])
        self.assertIs(self.open.restype, ctypes.c_int)
        self.assertIs(self.send.restype, ctypes.c_int)
        self.open.assert_not_called()
        self.send.assert_not_called()

    def test_libc_open_and_send_zero_use_fd(self):
        self.assertEqual(pidfd.pidfd_open(12345), 41)
        self.open.assert_called_once_with(12345, 0)
        self.assertIsNone(pidfd.pidfd_send_signal(41, 0))
        self.send.assert_called_once_with(41, 0, None, 0)
        pidfd.os.kill.assert_not_called()

    def test_libc_sigterm_is_fd_only(self):
        pidfd.pidfd_send_signal(41, signal.SIGTERM)
        self.send.assert_called_once_with(41, signal.SIGTERM, None, 0)
        pidfd.os.kill.assert_not_called()

    def test_python_apis_preferred_and_compatible(self):
        native_open, native_send = Mock(return_value=42), Mock(return_value=None)
        with patch.object(pidfd.os, "pidfd_open", native_open), \
                patch.object(pidfd.signal, "pidfd_send_signal", native_send):
            pidfd.require_available()
            self.assertEqual(pidfd.pidfd_open(12345), 42)
            self.assertIsNone(pidfd.pidfd_send_signal(42, 0))
        native_open.assert_called_once_with(12345, 0)
        native_send.assert_called_once_with(42, 0, None, 0)
        self.loader.assert_not_called()

    def test_mixed_python_and_libc_apis(self):
        with patch.object(pidfd.os, "pidfd_open", Mock(return_value=42)):
            pidfd.require_available()
            self.assertEqual(pidfd.pidfd_open(12345), 42)
            pidfd.pidfd_send_signal(42, 0)
        self.open.assert_not_called()
        self.send.assert_called_once_with(42, 0, None, 0)

    def test_native_error_never_falls_back_or_retries(self):
        with patch.object(pidfd.os, "pidfd_open", Mock(side_effect=ProcessLookupError(errno.ESRCH, "gone"))) as native:
            with self.assertRaises(ProcessLookupError):
                pidfd.pidfd_open(12345)
            native.assert_called_once()
        self.loader.assert_not_called()

    def test_libc_errno_preserves_exception_and_no_retry(self):
        for number, exception in ((errno.ESRCH, ProcessLookupError), (errno.EPERM, PermissionError),
                                  (errno.EBADF, OSError), (errno.ENOSYS, OSError)):
            with self.subTest(errno=number):
                def fail(*args):
                    ctypes.set_errno(number)
                    return -1
                self.send.reset_mock()
                self.send.side_effect = fail
                with self.assertRaises(exception) as caught:
                    pidfd.pidfd_send_signal(41, 0)
                self.assertEqual(caught.exception.errno, number)
                self.send.assert_called_once()
        pidfd.os.kill.assert_not_called()

    def test_libc_open_errno_is_not_returned_as_fd(self):
        def gone(*args):
            ctypes.set_errno(errno.ESRCH)
            return -1
        self.open.side_effect = gone
        with self.assertRaises(ProcessLookupError):
            pidfd.pidfd_open(12345)
        self.open.assert_called_once()

    def test_errno_is_reset_before_call(self):
        observed = []
        def success(*args):
            observed.append(ctypes.get_errno())
            return 0
        self.send.side_effect = success
        ctypes.set_errno(errno.EPERM)
        pidfd.pidfd_send_signal(41, 0)
        self.assertEqual(observed, [0])

    def test_invalid_or_protected_pid_rejected_before_any_backend(self):
        for value in (0, 1, -1, 21768, 1 << 31):
            with self.subTest(value=value), self.assertRaises(ValueError):
                pidfd.pidfd_open(value)
        self.loader.assert_not_called()
        pidfd.os.kill.assert_not_called()

    def test_no_pointer_flags_group_or_integer_wrapping(self):
        for args in ((-1, 0), (1 << 31, 0), (41, -1), (41, signal.NSIG),
                     (41, 0, object()), (41, 0, None, 1)):
            with self.subTest(length=len(args)), self.assertRaises(ValueError):
                pidfd.pidfd_send_signal(*args)
        with self.assertRaises(ValueError):
            pidfd.pidfd_open(12345, 1)
        with self.assertRaises(TypeError):
            pidfd.pidfd_open(12345.0)
        self.loader.assert_not_called()

    def test_missing_libc_or_export_fails_closed(self):
        self.loader.side_effect = OSError("unavailable")
        with self.assertRaises(NotImplementedError):
            pidfd.require_available()
        self.loader.side_effect = None
        self.loader.return_value = object()
        with self.assertRaises(NotImplementedError):
            pidfd.require_available()
        pidfd.os.kill.assert_not_called()


if __name__ == "__main__":
    unittest.main()
