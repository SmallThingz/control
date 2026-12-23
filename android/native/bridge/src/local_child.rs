//! Lifecycle of a locally spawned Linux/Android process group. The surrounding
//! process must retain its normal child-reaping disposition and leave reaping of
//! this child exclusively to the guard. Descendants that leave the group are
//! outside its scope.
use std::io;
use std::os::unix::process::CommandExt;
use std::process::{Child, ChildStderr, ChildStdin, ChildStdout, Command, ExitStatus};

pub struct LocalChild {
    child: Child,
    status: Option<ExitStatus>,
}

impl LocalChild {
    pub fn spawn(command: &mut Command) -> io::Result<Self> {
        let child = command.process_group(0).spawn()?;
        Ok(Self {
            child,
            status: None,
        })
    }

    pub fn take_stdin(&mut self) -> Option<ChildStdin> {
        self.child.stdin.take()
    }
    pub fn take_stdout(&mut self) -> Option<ChildStdout> {
        self.child.stdout.take()
    }
    pub fn take_stderr(&mut self) -> Option<ChildStderr> {
        self.child.stderr.take()
    }

    // WNOWAIT leaves even an exited leader's PID reserved until group cleanup.
    fn leader_exited(&self) -> io::Result<bool> {
        loop {
            let mut info: libc::siginfo_t = unsafe { std::mem::zeroed() };
            let rc = unsafe {
                libc::waitid(
                    libc::P_PID,
                    self.child.id(),
                    &mut info,
                    libc::WEXITED | libc::WNOHANG | libc::WNOWAIT,
                )
            };
            if rc == 0 {
                return Ok(unsafe { info.si_pid() } != 0);
            }
            let error = io::Error::last_os_error();
            if error.kind() != io::ErrorKind::Interrupted {
                return Err(error);
            }
        }
    }

    /// When the leader exits, stop any remaining group members before reaping it.
    pub fn try_finish(&mut self) -> io::Result<Option<ExitStatus>> {
        if let Some(status) = self.status {
            return Ok(Some(status));
        }
        if !self.leader_exited()? {
            return Ok(None);
        }
        self.finish().map(Some)
    }

    pub fn stop(&mut self) -> io::Result<ExitStatus> {
        if let Some(status) = self.status {
            return Ok(status);
        }
        self.leader_exited()?;
        self.finish()
    }

    fn finish(&mut self) -> io::Result<ExitStatus> {
        let pid = self.child.id() as libc::pid_t;
        if unsafe { libc::kill(-pid, libc::SIGKILL) } != 0 {
            let error = io::Error::last_os_error();
            if error.raw_os_error() != Some(libc::ESRCH) {
                return Err(error);
            }
        }
        // A live leader may have moved itself to another group.
        self.child.kill()?;
        let status = self.child.wait()?;
        self.status = Some(status);
        Ok(status)
    }
}

impl Drop for LocalChild {
    fn drop(&mut self) {
        let _ = self.stop();
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::os::unix::process::ExitStatusExt;
    use std::thread::sleep;
    use std::time::{Duration, Instant};

    #[test]
    fn normal_exit_is_preserved_and_cleanup_is_idempotent() {
        let mut child = LocalChild::spawn(Command::new("sh").args(["-c", "exit 17"])).unwrap();
        let deadline = Instant::now() + Duration::from_secs(5);
        loop {
            if let Some(status) = child.try_finish().unwrap() {
                assert_eq!(status.code(), Some(17));
                assert_eq!(child.stop().unwrap(), status);
                break;
            }
            assert!(Instant::now() < deadline);
            sleep(Duration::from_millis(5));
        }
    }

    #[test]
    fn stop_terminates_active_child() {
        let mut child = LocalChild::spawn(Command::new("sleep").arg("60")).unwrap();
        assert!(child.try_finish().unwrap().is_none());
        assert_eq!(child.stop().unwrap().signal(), Some(libc::SIGKILL));
    }

    #[test]
    fn child_pipes_preserve_bytes_and_eof() {
        use std::io::{Read, Write};
        use std::process::Stdio;

        let mut command = Command::new("cat");
        command.stdin(Stdio::piped()).stdout(Stdio::piped());
        let mut child = LocalChild::spawn(&mut command).unwrap();
        let input = "first\0second 😀\n".as_bytes();
        child.take_stdin().unwrap().write_all(input).unwrap();
        let mut output = Vec::new();
        child
            .take_stdout()
            .unwrap()
            .read_to_end(&mut output)
            .unwrap();
        assert_eq!(output, input);
    }

    #[test]
    fn leader_exit_closes_descendants_output_pipe() {
        use std::io::Read;
        use std::os::fd::OwnedFd;
        use std::os::unix::net::UnixStream;
        use std::process::Stdio;

        let (mut reader, writer) = UnixStream::pair().unwrap();
        reader
            .set_read_timeout(Some(Duration::from_secs(5)))
            .unwrap();
        let mut command = Command::new("sh");
        command
            .args(["-c", "sleep 60 & printf x; exit 4"])
            .stdout(Stdio::from(OwnedFd::from(writer)));
        let mut child = LocalChild::spawn(&mut command).unwrap();
        drop(command);
        let mut byte = [0];
        reader.read_exact(&mut byte).unwrap();
        assert_eq!(byte, [b'x']);
        let deadline = Instant::now() + Duration::from_secs(5);
        while child.try_finish().unwrap().is_none() {
            assert!(Instant::now() < deadline);
            sleep(Duration::from_millis(5));
        }
        assert_eq!(child.stop().unwrap().code(), Some(4));
        assert_eq!(reader.read(&mut byte).unwrap(), 0);
    }
}
