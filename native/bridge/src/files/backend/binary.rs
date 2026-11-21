use super::*;
use std::net::{Ipv4Addr, SocketAddr, TcpStream};
use std::time::Duration;
use subtle::ConstantTimeEq;

const CHUNK: usize = 32 * 1024;
const HANDSHAKE_TIMEOUT: Duration = Duration::from_secs(5);
const DATA_IDLE_TIMEOUT: Duration = Duration::from_secs(30);

pub(super) fn transfer(
    path: &Path,
    raw_path: &str,
    channel: &TransferChannel,
    kind: TransferKind,
    expected: Option<&str>,
    deadline: u64,
) -> Result<(u64, String), FileError> {
    let address = SocketAddr::from((Ipv4Addr::LOCALHOST, channel.port));
    let mut stream = TcpStream::connect_timeout(&address, HANDSHAKE_TIMEOUT)?;
    stream.set_read_timeout(Some(HANDSHAKE_TIMEOUT))?;
    stream.set_write_timeout(Some(HANDSHAKE_TIMEOUT))?;
    stream.write_all(channel.key.as_bytes())?;
    let mut ack = [0];
    stream.read_exact(&mut ack)?;
    if ack != [1] {
        return Err(FileError::Io);
    }
    stream.set_read_timeout(Some(DATA_IDLE_TIMEOUT))?;
    stream.set_write_timeout(Some(DATA_IDLE_TIMEOUT))?;
    match kind {
        TransferKind::Upload => {
            let (parent, name) = open_parent(path, raw_path, libc::O_RDONLY)?;
            let _lock = DirectoryWriteLock::acquire(&parent)?;
            let dir = parent.as_raw_fd();
            let existing = open_at(dir, &name, libc::O_RDONLY, 0);
            let original = match (expected, existing) {
                (Some("missing"), Err(error)) if error.kind() == io::ErrorKind::NotFound => None,
                (_, Err(error)) if error.kind() == io::ErrorKind::NotFound => {
                    return Err(FileError::Changed);
                }
                (_, Err(error)) => return Err(error.into()),
                (None | Some("missing"), Ok(_)) => return Err(FileError::Changed),
                (Some(expected), Ok(mut old)) => {
                    let before = old.metadata()?;
                    if !before.is_file() {
                        return Err(FileError::WrongFileType);
                    }
                    if before.len() > kind.limit() {
                        return Err(FileError::TooLarge);
                    }
                    if hash_existing(&mut old, kind.limit(), deadline)? != expected
                        || !same_metadata(&before, &old.metadata()?)
                    {
                        return Err(FileError::Changed);
                    }
                    Some((old, before))
                }
            };
            let random = getrandom::u64().map_err(|_| FileError::Io)?;
            let stage_name = CString::new(format!(".rc-file-{random:016x}")).unwrap();
            let mut file = open_at(
                dir,
                &stage_name,
                libc::O_WRONLY | libc::O_CREAT | libc::O_EXCL,
                0o600,
            )?;
            let stage = StagedFile {
                directory: dir,
                name: &stage_name,
            };
            let result = receive(&mut stream, &mut file, kind.limit(), deadline)?;
            if let Some((source, metadata)) = &original {
                preserve_metadata(source, metadata, &file)?;
            }
            file.sync_all()?;
            check_deadline(deadline)?;
            stream.write_all(&[2])?;
            let mut commit = [0];
            stream.read_exact(&mut commit)?;
            if commit != [1] {
                return Err(FileError::Expired);
            }
            if let Some((_, metadata)) = original {
                commit_replacement(dir, stage, &name, &metadata, deadline)?;
            } else {
                commit_missing(dir, stage, &name, deadline)?;
            }
            Ok(result)
        }
        TransferKind::Download | TransferKind::CatImage => {
            let (parent, name) = open_parent(path, raw_path, libc::O_PATH)?;
            let mut file = open_at(parent.as_raw_fd(), &name, libc::O_RDONLY, 0)?;
            let before = file.metadata()?;
            if !before.is_file() {
                return Err(FileError::WrongFileType);
            }
            if before.len() > kind.limit() {
                return Err(FileError::TooLarge);
            }
            send(
                &mut file,
                &mut stream,
                kind.limit(),
                deadline,
                |file, bytes| {
                    if before.len() != bytes || !same_metadata(&before, &file.metadata()?) {
                        return Err(FileError::Changed);
                    }
                    Ok(())
                },
            )
        }
    }
}

fn hash_existing(file: &mut File, limit: u64, deadline: u64) -> Result<String, FileError> {
    let mut total = 0;
    let mut sha = Sha256::new();
    let mut buf = [0; CHUNK];
    loop {
        check_deadline(deadline)?;
        let count = file.read(&mut buf)?;
        if count == 0 {
            return Ok(format!("{:x}", sha.finalize()));
        }
        if count as u64 > limit - total {
            return Err(FileError::TooLarge);
        }
        total += count as u64;
        sha.update(&buf[..count]);
    }
}

fn receive(
    input: &mut impl Read,
    output: &mut impl Write,
    limit: u64,
    deadline: u64,
) -> Result<(u64, String), FileError> {
    let mut total = 0;
    let mut sha = Sha256::new();
    let mut buf = [0; CHUNK];
    loop {
        check_deadline(deadline)?;
        let mut frame = [0; 4];
        input.read_exact(&mut frame)?;
        let count = u32::from_be_bytes(frame) as usize;
        if count == 0 {
            break;
        }
        if count > CHUNK || count as u64 > limit - total {
            return Err(FileError::TooLarge);
        }
        input.read_exact(&mut buf[..count])?;
        sha.update(&buf[..count]);
        output.write_all(&buf[..count])?;
        total += count as u64;
    }
    let mut claimed = [0; 32];
    input.read_exact(&mut claimed)?;
    let hash = sha.finalize();
    if !bool::from(hash[..].ct_eq(&claimed)) {
        return Err(FileError::Changed);
    }
    Ok((total, format!("{hash:x}")))
}

fn send<I: Read>(
    input: &mut I,
    output: &mut impl Write,
    limit: u64,
    deadline: u64,
    stable: impl FnOnce(&I, u64) -> Result<(), FileError>,
) -> Result<(u64, String), FileError> {
    let mut total = 0;
    let mut sha = Sha256::new();
    let mut buf = [0; CHUNK];
    loop {
        check_deadline(deadline)?;
        let count = input.read(&mut buf)?;
        if count == 0 {
            break;
        }
        if count as u64 > limit - total {
            return Err(FileError::TooLarge);
        }
        output.write_all(&(count as u32).to_be_bytes())?;
        output.write_all(&buf[..count])?;
        sha.update(&buf[..count]);
        total += count as u64;
    }
    stable(input, total)?;
    let hash = sha.finalize();
    output.write_all(&[0; 4])?;
    output.write_all(&hash)?;
    Ok((total, format!("{hash:x}")))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn binary_frames_validate_length_digest_and_source_stability() {
        let original = [0, 1, 255, 254, 3];
        let mut sent = Vec::new();
        let expected = send(&mut original.as_slice(), &mut sent, 5, u64::MAX, |_, _| {
            Ok(())
        })
        .unwrap();
        let mut restored = Vec::new();
        assert_eq!(
            receive(&mut sent.as_slice(), &mut restored, 5, u64::MAX).unwrap(),
            expected
        );
        assert_eq!(restored, original);
        assert!(receive(&mut sent.as_slice(), &mut Vec::new(), 4, u64::MAX).is_err());
        assert!(receive(&mut &sent[..sent.len() - 1], &mut Vec::new(), 5, u64::MAX).is_err());
        sent[4] = 99;
        assert_eq!(
            receive(&mut sent.as_slice(), &mut Vec::new(), 5, u64::MAX),
            Err(FileError::Changed)
        );
        let mut rejected = Vec::new();
        assert_eq!(
            send(
                &mut original.as_slice(),
                &mut rejected,
                5,
                u64::MAX,
                |_, _| Err(FileError::Changed)
            ),
            Err(FileError::Changed)
        );
        assert!(receive(&mut rejected.as_slice(), &mut Vec::new(), 5, u64::MAX).is_err());
    }
}
