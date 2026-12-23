use super::*;

mod binary;
use std::ffi::{CStr, CString};
use std::fs::{File, Metadata, OpenOptions};
use std::io::{self, Read, Write};
use std::os::fd::{AsRawFd, FromRawFd, RawFd};
use std::os::unix::fs::{MetadataExt, OpenOptionsExt};
use std::path::Path;

impl From<io::Error> for FileError {
    fn from(error: io::Error) -> Self {
        match error.kind() {
            io::ErrorKind::NotFound => Self::NotFound,
            io::ErrorKind::PermissionDenied => Self::PermissionDenied,
            io::ErrorKind::WouldBlock => Self::Busy,
            _ if matches!(
                error.raw_os_error(),
                Some(libc::ELOOP | libc::EISDIR | libc::ENOTDIR)
            ) =>
            {
                Self::WrongFileType
            }
            _ => Self::Io,
        }
    }
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
pub struct HelperRequest {
    pub uid: u32,
    file_route: Option<HelperRoute>,
    pub deadline: u64,
    pub file: FileRequest,
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct HelperRoute {
    scope: String,
    root: String,
    owner_uid: u32,
    owner_gid: u32,
    scratch: Option<AppScratch>,
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct AppScratch {
    name: String,
    parent_dev: u64,
    parent_ino: u64,
    dev: u64,
    ino: u64,
}

impl AppScratch {
    fn valid_name(&self) -> bool {
        self.name.strip_prefix(".rc-file-").is_some_and(|id| {
            id.len() == 32
                && id
                    .bytes()
                    .all(|byte| matches!(byte, b'0'..=b'9' | b'a'..=b'f'))
        })
    }
}

impl HelperRoute {
    fn validate(&self, file: &FileRequest, uid: u32) -> Result<(), FileError> {
        let user = self.owner_uid / 100_000;
        let path = file.path();
        if !(10_000..=19_999).contains(&(self.owner_uid % 100_000))
            || self.owner_gid != self.owner_uid
            || !valid_physical_path(&self.root)
            || !valid_physical_path(path)
            || !Path::new(path).starts_with(&self.root)
        {
            return Err(FileError::PermissionDenied);
        }
        let mutation = matches!(
            file,
            FileRequest::Write { .. }
                | FileRequest::Patch { .. }
                | FileRequest::Delete { .. }
                | FileRequest::Transfer {
                    kind: TransferKind::Upload,
                    ..
                }
        );
        let needs_scratch = self.scope == "control"
            && uid == 0
            && mutation
            && !matches!(file, FileRequest::Delete { .. });
        if self.scratch.is_some() != needs_scratch
            || self.scratch.as_ref().is_some_and(|s| {
                !s.valid_name() || path.rsplit('/').next() == Some(s.name.as_str())
            })
        {
            return Err(FileError::PermissionDenied);
        }
        if let FileRequest::Cd { cwd, .. } = file {
            self.validate(
                &FileRequest::List {
                    path: cwd.clone(),
                    offset: None,
                    limit: None,
                },
                uid,
            )?;
        }
        if path == self.root
            && !matches!(
                file,
                FileRequest::Cd { .. } | FileRequest::Context { .. } | FileRequest::List { .. }
            )
        {
            return Err(FileError::PermissionDenied);
        }
        let private = format!("/data/user/{user}");
        let valid = match self.scope.as_str() {
            "control" => {
                [
                    "app.smallthingz.control",
                    "app.smallthingz.control.diagnostic",
                    "app.smallthingz.control.uiqa.cloud",
                ]
                .iter()
                .any(|package| {
                    self.root == format!("{private}/{package}/files")
                        || (user == 0 && self.root == format!("/data/data/{package}/files"))
                }) && (uid == self.owner_uid || (mutation && uid == 0))
            }
            "termux" => {
                ["home", "usr"]
                    .iter()
                    .any(|dir| self.root == format!("{private}/com.termux/files/{dir}"))
                    && uid != self.owner_uid
                    && uid / 100_000 == user
                    && (10_000..=19_999).contains(&(uid % 100_000))
            }
            "shared" => {
                let tail = path.strip_prefix(&self.root).unwrap().to_ascii_lowercase();
                self.root == format!("/storage/emulated/{user}")
                    && (uid == self.owner_uid || (mutation && uid == 0))
                    && !(tail == "/android"
                        || (tail.starts_with("/android/")
                            && tail != "/android/media"
                            && !tail.starts_with("/android/media/")))
            }
            _ => false,
        };
        if !valid {
            return Err(FileError::PermissionDenied);
        }
        Ok(())
    }
}

// Resolve the trusted Android user-zero alias only. All components beneath
// the selected root must agree with the physical path of the open descriptor.
fn check_directory(
    route: Option<&HelperRoute>,
    directory: &File,
    expected: &Path,
) -> Result<(), FileError> {
    let Some(route) = route else {
        return Ok(());
    };
    let physical = std::fs::read_link(format!("/proc/self/fd/{}", directory.as_raw_fd()))?;
    let normalize = |path: &Path| match path.strip_prefix("/data/data") {
        Ok(tail) => Path::new("/data/user/0").join(tail),
        Err(_) => path.to_owned(),
    };
    if normalize(expected) != normalize(&physical) || !expected.starts_with(&route.root) {
        return Err(FileError::Changed);
    }
    if route.scope == "control" {
        let root = open_directory(Path::new(&route.root), libc::O_PATH | libc::O_NOFOLLOW)?;
        let observed = root.metadata()?;
        if observed.uid() != route.owner_uid || observed.gid() != route.owner_gid {
            return Err(FileError::PermissionDenied);
        }
    }
    Ok(())
}

fn root_control(route: Option<&HelperRoute>) -> Option<&HelperRoute> {
    route.filter(|route| route.scope == "control" && unsafe { libc::geteuid() } == 0)
}

fn validate_control_reader(route: &HelperRoute, file: &File) -> Result<(), FileError> {
    let metadata = file.metadata()?;
    if metadata.uid() != route.owner_uid || metadata.mode() & 0o400 == 0 {
        return Err(FileError::MetadataUnsupported);
    }
    #[cfg(target_os = "android")]
    {
        // Require the same complete SELinux context (including MLS categories)
        // as the verified files directory. Never relabel an existing inode.
        let directory = open_directory(Path::new(&route.root), libc::O_NOFOLLOW)?;
        check_directory(Some(route), &directory, Path::new(&route.root))?;
        if security_context(&directory)? != security_context(file)? {
            return Err(FileError::MetadataUnsupported);
        }
    }
    Ok(())
}

#[cfg(target_os = "android")]
fn security_context(file: &File) -> Result<Vec<u8>, FileError> {
    let mut value = vec![0u8; 4096];
    let count = unsafe {
        libc::fgetxattr(
            file.as_raw_fd(),
            c"security.selinux".as_ptr(),
            value.as_mut_ptr().cast(),
            value.len(),
        )
    };
    if count <= 0 {
        return Err(FileError::MetadataUnsupported);
    }
    value.truncate(count as usize);
    Ok(value)
}

fn stage_metadata(
    route: Option<&HelperRoute>,
    source: Option<(&File, &Metadata)>,
    stage: &File,
) -> Result<(), FileError> {
    if route.is_some_and(|r| r.scope == "shared") {
        // The emulated filesystem assigns ownership and permissions on creation.
        if source.is_some_and(|(_, m)| m.nlink() != 1) {
            return Err(FileError::MetadataUnsupported);
        }
        return Ok(());
    }
    let control = root_control(route);
    if let Some((source, metadata)) = source {
        if let Some(route) = control {
            validate_control_reader(route, source)?;
        }
        preserve_metadata(source, metadata, stage)?;
    }
    if let Some(route) = control {
        validate_control_reader(route, stage)?;
    }
    Ok(())
}

/// Execute in the dedicated, single-request helper process. A directory probe changes its cwd.
pub fn execute(request: HelperRequest) -> Option<FileResult> {
    let uid = unsafe { libc::geteuid() };
    if uid != request.uid || !request.file.valid_request() {
        return None;
    }
    let mut result = FileResult {
        uid,
        op: request.file.op().into(),
        status: "ok".into(),
        cwd: None,
        text: None,
        sha256: None,
        entries: None,
        next_offset: None,
        error: None,
        transfer_id: None,
        bytes: None,
        name: None,
    };
    if let Err(error) = process(
        &request.file,
        request.file_route.as_ref(),
        request.deadline,
        &mut result,
    ) {
        result.status = "error".into();
        result.error = Some(error);
    }
    Some(result)
}

fn check_deadline(deadline: u64) -> Result<(), FileError> {
    let mut time = std::mem::MaybeUninit::<libc::timespec>::uninit();
    if unsafe { libc::clock_gettime(libc::CLOCK_BOOTTIME, time.as_mut_ptr()) } != 0 {
        return Err(FileError::Io);
    }
    let time = unsafe { time.assume_init() };
    if time.tv_sec as u64 * 1000 + time.tv_nsec as u64 / 1_000_000 >= deadline {
        return Err(FileError::Expired);
    }
    Ok(())
}

fn process(
    request: &FileRequest,
    route: Option<&HelperRoute>,
    deadline: u64,
    result: &mut FileResult,
) -> Result<(), FileError> {
    check_deadline(deadline)?;
    if let Some(route) = route {
        route.validate(request, result.uid)?;
    }
    let path = Path::new(request.path());
    match request {
        FileRequest::Transfer {
            kind,
            id,
            attachment: None,
            expected_sha256,
            channel: Some(channel),
            ..
        } => {
            let (bytes, sha) = binary::transfer(
                path,
                request.path(),
                route,
                channel,
                *kind,
                expected_sha256.as_deref(),
                deadline,
            )?;
            result.bytes = Some(bytes);
            result.sha256 = Some(sha);
            result.transfer_id = Some(id.clone());
            result.name = request.path().rsplit('/').next().map(str::to_owned);
        }
        FileRequest::Transfer { .. } => return Err(FileError::Io),
        FileRequest::Cd { cwd, .. } => {
            if let Some(route) = route {
                let directories = context_directories(path, Some(route), deadline)?;
                let directory = directories.last().ok_or(FileError::WrongFileType)?;
                if unsafe { libc::fchdir(directory.as_raw_fd()) } != 0 {
                    return Err(io::Error::last_os_error().into());
                }
                check_directory(Some(route), directory, path)?;
                check_deadline(deadline)?;
                result.cwd = Some(request.path().into());
                return Ok(());
            }
            if path.is_relative() {
                std::env::set_current_dir(cwd)?;
            }
            std::env::set_current_dir(path)?;
            let physical = std::env::current_dir()?
                .into_os_string()
                .into_string()
                .map_err(|_| FileError::InvalidUtf8)?;
            if !valid_physical_path(&physical) {
                return Err(FileError::WrongFileType);
            }
            check_deadline(deadline)?;
            result.cwd = Some(physical);
        }
        FileRequest::Read { offset, limit, .. } => {
            // Lookup of a known name uses the directory's search permission.
            let (parent, name) = open_parent(path, request.path(), route, libc::O_PATH)?;
            let (text, _) = read_file(open_at(parent.as_raw_fd(), &name, libc::O_RDONLY, 0)?)?;
            text_page(&text, *offset, *limit, None, result)?;
        }
        FileRequest::Context {
            offset,
            limit,
            expected_sha256,
            ..
        } => {
            let text = project_context(path, route, deadline)?;
            text_page(&text, *offset, *limit, expected_sha256.as_deref(), result)?;
        }
        FileRequest::List { offset, limit, .. } => {
            let trimmed = request.path().trim_end_matches('/');
            let directory = open_directory(
                Path::new(if trimmed.is_empty() { "/" } else { trimmed }),
                libc::O_NOFOLLOW,
            )?;
            check_directory(route, &directory, path)?;
            let mut entries = directory_entries(directory, deadline)?;
            let start = offset.unwrap_or(0);
            if start > entries.len() {
                return Err(FileError::InvalidOffset);
            }
            let mut wire_left = PAYLOAD_WIRE_BUDGET;
            let count = entries[start..]
                .iter()
                .take(limit.unwrap_or(LIST_DEFAULT))
                .take_while(|entry| {
                    let wire = entry.wire_size();
                    if wire > wire_left {
                        return false;
                    }
                    wire_left -= wire;
                    true
                })
                .count();
            let end = start + count;
            result.next_offset = (end < entries.len()).then_some(end);
            result.entries = Some(entries.drain(start..end).collect());
        }
        FileRequest::Delete {
            expected_sha256, ..
        } => {
            let (parent, name) = open_parent(path, request.path(), route, libc::O_RDONLY)?;
            let _lock = DirectoryWriteLock::acquire(&parent)?;
            let dir = parent.as_raw_fd();
            let check_parent = || -> Result<(), FileError> {
                if route.is_some() {
                    return check_directory(
                        route,
                        &parent,
                        path.parent().ok_or(FileError::WrongFileType)?,
                    );
                }
                let physical = std::fs::read_link(format!("/proc/self/fd/{dir}"))?;
                if Some(physical.as_path()) != path.parent() {
                    return Err(FileError::Changed);
                }
                Ok(())
            };
            check_parent()?;
            let mut source = open_at(dir, &name, libc::O_RDONLY, 0)?;
            let before = source.metadata()?;
            if !before.is_file() {
                return Err(FileError::WrongFileType);
            }
            let digest = binary::hash_existing(&mut source, MAX_TRANSFER_BYTES, deadline)?;
            if digest != *expected_sha256 {
                return Err(FileError::Changed);
            }
            check_parent()?;
            let current = open_at(dir, &name, libc::O_PATH, 0)?.metadata()?;
            if !same_metadata(&before, &current) {
                return Err(FileError::Changed);
            }
            check_deadline(deadline)?;
            if unsafe { libc::unlinkat(dir, name.as_ptr(), 0) } != 0 {
                return Err(io::Error::last_os_error().into());
            }
            sync_committed_directory(&parent)?;
            result.sha256 = Some(digest);
        }
        FileRequest::Write {
            text,
            expected_sha256,
            ..
        } => {
            result.sha256 = Some(mutate(
                path,
                request.path(),
                route,
                expected_sha256,
                deadline,
                |_| Ok(text.clone()),
            )?);
        }
        FileRequest::Patch {
            old_text,
            new_text,
            expected_sha256,
            ..
        } => {
            result.sha256 = Some(mutate(
                path,
                request.path(),
                route,
                expected_sha256,
                deadline,
                |text| {
                    let mut matches = text.match_indices(old_text);
                    let Some((start, _)) = matches.next() else {
                        return Err(FileError::ContextMissing);
                    };
                    // Include overlapping matches when checking for ambiguous context.
                    let following = start + text[start..].chars().next().unwrap().len_utf8();
                    if text[following..].contains(old_text) {
                        return Err(FileError::ContextAmbiguous);
                    }
                    let mut edited = text.to_owned();
                    edited.replace_range(start..start + old_text.len(), new_text);
                    Ok(edited)
                },
            )?);
        }
    }
    Ok(())
}

fn text_page(
    text: &str,
    offset: Option<usize>,
    limit: Option<usize>,
    expected_sha256: Option<&str>,
    result: &mut FileResult,
) -> Result<(), FileError> {
    let sha256 = hash(text);
    if expected_sha256.is_some_and(|expected| expected != sha256) {
        return Err(FileError::Changed);
    }
    let start = offset.unwrap_or(0);
    if !text.is_char_boundary(start) {
        return Err(FileError::InvalidOffset);
    }
    let mut bytes_left = limit.unwrap_or(READ_DEFAULT);
    let mut wire_left = PAYLOAD_WIRE_BUDGET;
    let mut end = start;
    for character in text[start..].chars() {
        let bytes = character.len_utf8();
        let wire = escaped_char_size(character);
        if bytes > bytes_left || wire > wire_left {
            break;
        }
        bytes_left -= bytes;
        wire_left -= wire;
        end += bytes;
    }
    result.sha256 = Some(sha256);
    result.next_offset = (end < text.len()).then_some(end);
    result.text = Some(text[start..end].to_owned());
    Ok(())
}

fn context_directories(
    cwd: &Path,
    route: Option<&HelperRoute>,
    deadline: u64,
) -> Result<Vec<File>, FileError> {
    let mut root = route
        .map_or(Path::new("/"), |r| Path::new(&r.root))
        .to_owned();
    let relative = cwd
        .strip_prefix(&root)
        .map_err(|_| FileError::PermissionDenied)?;
    // Android/media is the only admitted subtree inside shared Android.
    let mut components = relative.iter();
    if let Some(android) = components.next().filter(|c| {
        route.is_some_and(|r| r.scope == "shared")
            && c.as_encoded_bytes().eq_ignore_ascii_case(b"Android")
    }) {
        let media = components.next().ok_or(FileError::PermissionDenied)?;
        if !media.as_encoded_bytes().eq_ignore_ascii_case(b"media") {
            return Err(FileError::PermissionDenied);
        }
        root = root.join(android).join(media);
    }
    let directory = open_directory(&root, libc::O_PATH | libc::O_NOFOLLOW)?;
    check_directory(route, &directory, &root)?;
    let mut directories = vec![directory];
    for component in cwd
        .strip_prefix(&root)
        .map_err(|_| FileError::PermissionDenied)?
        .iter()
    {
        check_deadline(deadline)?;
        // Walk the physical path from cd without following any replacement symlink.
        let component =
            CString::new(component.as_encoded_bytes()).map_err(|_| FileError::WrongFileType)?;
        let directory = open_at(
            directories.last().unwrap().as_raw_fd(),
            &component,
            libc::O_PATH | libc::O_DIRECTORY,
            0,
        )?;
        directories.push(directory);
    }
    Ok(directories)
}

fn project_context(
    cwd: &Path,
    route: Option<&HelperRoute>,
    deadline: u64,
) -> Result<String, FileError> {
    let directories = context_directories(cwd, route, deadline)?;
    let paths: Vec<_> = cwd.ancestors().collect();
    let mut root_distance = 0;
    for (distance, directory) in directories.iter().rev().enumerate() {
        check_deadline(deadline)?;
        match open_at(directory.as_raw_fd(), c".git", libc::O_PATH, 0) {
            Ok(marker) => {
                let kind = marker.metadata()?.file_type();
                if !kind.is_dir() && !kind.is_file() {
                    return Err(FileError::WrongFileType);
                }
                root_distance = distance;
                break;
            }
            Err(error) if error.kind() == io::ErrorKind::NotFound => {}
            Err(error) => return Err(error.into()),
        }
    }

    let mut text = String::new();
    for distance in (0..=root_distance).rev() {
        check_deadline(deadline)?;
        let directory = &directories[directories.len() - 1 - distance];
        for (name, display_name) in [
            (c"AGENTS.override.md", "AGENTS.override.md"),
            (c"AGENTS.md", "AGENTS.md"),
        ] {
            let file = match open_at(directory.as_raw_fd(), name, libc::O_RDONLY, 0) {
                Ok(file) => file,
                Err(error) if error.kind() == io::ErrorKind::NotFound => continue,
                Err(error) => return Err(error.into()),
            };
            let (contents, _) = read_file(file)?;
            let path = paths[distance].join(display_name);
            let source = path.to_str().ok_or(FileError::InvalidUtf8)?;
            let heading = format!("## {source}\n\n");
            if text.len() + heading.len() + contents.len() + 2 > FILE_LIMIT {
                return Err(FileError::TooLarge);
            }
            text.push_str(&heading);
            text.push_str(&contents);
            text.push_str("\n\n");
            break;
        }
    }

    // A moved or replaced directory must not turn a verified cwd into a different tree.
    let current = context_directories(cwd, route, deadline)?;
    for (before, after) in directories.iter().zip(current.iter()) {
        let before = before.metadata()?;
        let after = after.metadata()?;
        if before.dev() != after.dev() || before.ino() != after.ino() {
            return Err(FileError::Changed);
        }
    }
    check_deadline(deadline)?;
    Ok(text)
}

fn open_directory(path: &Path, flags: i32) -> io::Result<File> {
    OpenOptions::new()
        .read(true)
        .custom_flags(libc::O_DIRECTORY | flags)
        .open(path)
}

fn open_parent(
    path: &Path,
    raw_path: &str,
    route: Option<&HelperRoute>,
    flags: i32,
) -> Result<(File, CString), FileError> {
    let name = raw_path
        .rsplit('/')
        .next()
        .ok_or(FileError::WrongFileType)?;
    if name.is_empty() || matches!(name, "." | "..") {
        return Err(FileError::WrongFileType);
    }
    let parent = open_directory(path.parent().ok_or(FileError::WrongFileType)?, flags)?;
    check_directory(
        route,
        &parent,
        path.parent().ok_or(FileError::WrongFileType)?,
    )?;
    Ok((
        parent,
        CString::new(name).map_err(|_| FileError::WrongFileType)?,
    ))
}

fn open_at(dir: RawFd, name: &CStr, flags: i32, mode: libc::mode_t) -> io::Result<File> {
    let fd = unsafe {
        libc::openat(
            dir,
            name.as_ptr(),
            flags | libc::O_CLOEXEC | libc::O_NOFOLLOW | libc::O_NONBLOCK,
            mode,
        )
    };
    if fd < 0 {
        Err(io::Error::last_os_error())
    } else {
        Ok(unsafe { File::from_raw_fd(fd) })
    }
}

fn read_file(file: File) -> Result<(String, Metadata), FileError> {
    let before = file.metadata()?;
    if !before.is_file() {
        return Err(FileError::WrongFileType);
    }
    if before.len() > FILE_LIMIT as u64 {
        return Err(FileError::TooLarge);
    }
    let mut bytes = Vec::with_capacity(before.len() as usize);
    (&file)
        .take(FILE_LIMIT as u64 + 1)
        .read_to_end(&mut bytes)?;
    if bytes.len() > FILE_LIMIT {
        return Err(FileError::TooLarge);
    }
    if !same_metadata(&before, &file.metadata()?) {
        return Err(FileError::Changed);
    }
    Ok((
        String::from_utf8(bytes).map_err(|_| FileError::InvalidUtf8)?,
        before,
    ))
}

fn same_metadata(before: &Metadata, after: &Metadata) -> bool {
    before.dev() == after.dev()
        && before.ino() == after.ino()
        && before.len() == after.len()
        && before.mtime() == after.mtime()
        && before.mtime_nsec() == after.mtime_nsec()
        && before.ctime() == after.ctime()
        && before.ctime_nsec() == after.ctime_nsec()
}

// Use a directory stream on the already-open descriptor to keep the lookup pinned.
fn directory_entries(file: File, deadline: u64) -> Result<Vec<FileEntry>, FileError> {
    let mut entries = Vec::new();
    use std::os::fd::IntoRawFd;
    let fd = file.into_raw_fd();
    let stream = unsafe { libc::fdopendir(fd) };
    if stream.is_null() {
        let error = io::Error::last_os_error();
        unsafe { libc::close(fd) };
        return Err(error.into());
    }
    struct Dir(*mut libc::DIR);
    impl Drop for Dir {
        fn drop(&mut self) {
            unsafe { libc::closedir(self.0) };
        }
    }
    let stream = Dir(stream);
    loop {
        check_deadline(deadline)?;
        set_errno_zero();
        let entry = unsafe { libc::readdir(stream.0) };
        if entry.is_null() {
            let error = io::Error::last_os_error();
            if error.raw_os_error() != Some(0) {
                return Err(error.into());
            }
            break;
        }
        let name = unsafe { CStr::from_ptr((*entry).d_name.as_ptr()) };
        let name_text = name.to_str().map_err(|_| FileError::InvalidUtf8)?;
        if matches!(name_text, "." | "..") {
            continue;
        }
        if entries.len() == DIRECTORY_LIMIT {
            return Err(FileError::TooLarge);
        }
        let kind = match unsafe { (*entry).d_type } {
            libc::DT_REG => "file",
            libc::DT_DIR => "directory",
            libc::DT_LNK => "symlink",
            libc::DT_UNKNOWN => {
                let mut stat = std::mem::MaybeUninit::<libc::stat>::uninit();
                if unsafe {
                    libc::fstatat(
                        fd,
                        name.as_ptr(),
                        stat.as_mut_ptr(),
                        libc::AT_SYMLINK_NOFOLLOW,
                    )
                } != 0
                {
                    return Err(io::Error::last_os_error().into());
                }
                match unsafe { stat.assume_init().st_mode } & libc::S_IFMT {
                    libc::S_IFREG => "file",
                    libc::S_IFDIR => "directory",
                    libc::S_IFLNK => "symlink",
                    _ => "other",
                }
            }
            _ => "other",
        };
        entries.push(FileEntry {
            name: name_text.into(),
            kind: kind.into(),
        });
    }
    entries.sort_unstable_by(|left, right| left.name.cmp(&right.name));
    Ok(entries)
}

fn set_errno_zero() {
    #[cfg(target_os = "android")]
    unsafe {
        *libc::__errno() = 0;
    }
    #[cfg(target_os = "linux")]
    unsafe {
        *libc::__errno_location() = 0;
    }
}

/// Android application identities use named staging upfront: creating an
/// anonymous inode does not establish permission to publish it via procfs.
/// Other identities prefer anonymous staging, with the existing unsupported-
/// filesystem fallback. Neither route retries a permission-denied operation.
/// Named staging has ordinary Drop cleanup, not a crash-recovery guarantee.
struct StagedFile<'a> {
    file: File,
    directory: &'a File,
    name: Option<CString>,
}

impl<'a> StagedFile<'a> {
    fn for_publication(
        directory: &'a File,
        route: Option<&HelperRoute>,
    ) -> Result<Self, FileError> {
        let Some(route) = root_control(route) else {
            return Self::create(directory);
        };
        let scratch = route.scratch.as_ref().ok_or(FileError::PermissionDenied)?;
        Self::open_app_scratch(directory, route, scratch)
    }

    fn open_app_scratch(
        directory: &'a File,
        route: &HelperRoute,
        scratch: &AppScratch,
    ) -> Result<Self, FileError> {
        let parent = directory.metadata()?;
        if !scratch.valid_name()
            || (parent.dev(), parent.ino()) != (scratch.parent_dev, scratch.parent_ino)
        {
            return Err(FileError::Changed);
        }
        let name = CString::new(scratch.name.as_str()).map_err(|_| FileError::WrongFileType)?;
        let dir = directory.as_raw_fd();
        let verify = |metadata: Metadata| {
            if (metadata.dev(), metadata.ino()) != (scratch.dev, scratch.ino)
                || !metadata.is_file()
                || metadata.nlink() != 1
                || metadata.len() != 0
                || (metadata.uid(), metadata.gid()) != (route.owner_uid, route.owner_gid)
                || metadata.mode() & 0o7777 != 0o600
            {
                return Err(FileError::MetadataUnsupported);
            }
            Ok(())
        };
        // Inspect the entry without opening devices, then independently check the
        // writable descriptor. Never create, truncate, chown or relabel it.
        verify(open_at(dir, &name, libc::O_PATH, 0)?.metadata()?)?;
        let file = open_at(dir, &name, libc::O_WRONLY, 0)?;
        verify(file.metadata()?)?;
        validate_control_reader(route, &file)?;
        let stage = Self {
            file,
            directory,
            name: Some(name),
        };
        stage.validate_named()?;
        Ok(stage)
    }

    fn create(directory: &'a File) -> Result<Self, FileError> {
        Self::create_for_identity(
            directory,
            cfg!(target_os = "android"),
            unsafe { libc::geteuid() },
            || {
                open_at(
                    directory.as_raw_fd(),
                    c".",
                    libc::O_TMPFILE | libc::O_WRONLY,
                    0o600,
                )
            },
        )
    }

    fn create_for_identity(
        directory: &'a File,
        android: bool,
        uid: u32,
        anonymous: impl FnOnce() -> io::Result<File>,
    ) -> Result<Self, FileError> {
        // Android assigns application IDs 10000..19999 within each 100000-UID
        // user/profile range. Do not classify a secondary user's root/system/
        // shell or isolated identities as an ordinary installed application.
        if android && (10_000..20_000).contains(&(uid % 100_000)) {
            Self::create_named(directory)
        } else {
            Self::create_with(directory, anonymous)
        }
    }

    fn create_named(directory: &'a File) -> Result<Self, FileError> {
        Self::create_named_with(directory, |name| {
            open_at(
                directory.as_raw_fd(),
                name,
                libc::O_WRONLY | libc::O_CREAT | libc::O_EXCL,
                0o600,
            )
        })
    }

    fn create_named_with(
        directory: &'a File,
        create: impl FnOnce(&CStr) -> io::Result<File>,
    ) -> Result<Self, FileError> {
        let name = stage_name()?;
        let file = create(&name)?;
        Ok(Self {
            file,
            directory,
            name: Some(name),
        })
    }

    fn create_with(
        directory: &'a File,
        anonymous: impl FnOnce() -> io::Result<File>,
    ) -> Result<Self, FileError> {
        match anonymous() {
            Ok(file) => Ok(Self {
                file,
                directory,
                name: None,
            }),
            Err(error) if anonymous_staging_unsupported(&error) => Self::create_named(directory),
            Err(error) => Err(error.into()),
        }
    }

    fn ensure_named(&mut self) -> Result<(), FileError> {
        if self.name.is_none() {
            let name = stage_name()?;
            self.link(self.directory.as_raw_fd(), &name)?;
            self.name = Some(name);
        }
        self.validate_named()
    }

    fn validate_named(&self) -> Result<(), FileError> {
        if let Some(name) = &self.name {
            let current = open_at(self.directory.as_raw_fd(), name, libc::O_PATH, 0)
                .and_then(|file| file.metadata())
                .map_err(|_| FileError::Changed)?;
            let original = self.file.metadata()?;
            if original.dev() != current.dev()
                || original.ino() != current.ino()
                || original.nlink() != 1
            {
                return Err(FileError::Changed);
            }
        }
        Ok(())
    }

    fn link(&self, directory: RawFd, name: &CStr) -> io::Result<()> {
        // AT_EMPTY_PATH works without procfs for callers with the required
        // capability. Ordinary application UIDs use their own procfs fd link.
        if unsafe {
            libc::linkat(
                self.file.as_raw_fd(),
                c"".as_ptr(),
                directory,
                name.as_ptr(),
                libc::AT_EMPTY_PATH,
            )
        } == 0
        {
            return Ok(());
        }
        let error = io::Error::last_os_error();
        if !matches!(error.raw_os_error(), Some(libc::EPERM | libc::ENOENT)) {
            return Err(error);
        }
        let fd_path = CString::new(format!("/proc/self/fd/{}", self.file.as_raw_fd())).unwrap();
        if unsafe {
            libc::linkat(
                libc::AT_FDCWD,
                fd_path.as_ptr(),
                directory,
                name.as_ptr(),
                libc::AT_SYMLINK_FOLLOW,
            )
        } != 0
        {
            return Err(io::Error::last_os_error());
        }
        Ok(())
    }
}

fn stage_name() -> Result<CString, FileError> {
    Ok(CString::new(format!(
        ".rc-file-{:016x}",
        getrandom::u64().map_err(|_| FileError::Io)?
    ))
    .unwrap())
}

fn anonymous_staging_unsupported(error: &io::Error) -> bool {
    matches!(
        error.raw_os_error(),
        Some(libc::EOPNOTSUPP | libc::EINVAL | libc::EISDIR | libc::ENOSYS | libc::ENOENT)
    )
}

impl Drop for StagedFile<'_> {
    fn drop(&mut self) {
        let Some(name) = &self.name else {
            return;
        };
        // Leave an observed replacement at the old name alone. This check and
        // unlink are not atomic against unrelated writers of the directory.
        let owned = self.file.metadata().ok().zip(
            open_at(self.directory.as_raw_fd(), name, libc::O_PATH, 0)
                .and_then(|file| file.metadata())
                .ok(),
        );
        if owned.is_some_and(|(stage, current)| {
            stage.dev() == current.dev() && stage.ino() == current.ino()
        }) {
            unsafe { libc::unlinkat(self.directory.as_raw_fd(), name.as_ptr(), 0) };
        }
    }
}

struct DirectoryWriteLock<'a>(&'a File);
impl<'a> DirectoryWriteLock<'a> {
    fn acquire(directory: &'a File) -> Result<Self, FileError> {
        if unsafe { libc::flock(directory.as_raw_fd(), libc::LOCK_EX | libc::LOCK_NB) } != 0 {
            return Err(io::Error::last_os_error().into());
        }
        Ok(Self(directory))
    }
}

impl Drop for DirectoryWriteLock<'_> {
    fn drop(&mut self) {
        // A forked child can still hold this open file description until exec.
        unsafe { libc::flock(self.0.as_raw_fd(), libc::LOCK_UN) };
    }
}

fn mutate(
    path: &Path,
    raw_path: &str,
    route: Option<&HelperRoute>,
    expected: &str,
    deadline: u64,
    edit: impl FnOnce(&str) -> Result<String, FileError>,
) -> Result<String, FileError> {
    let (parent, name) = open_parent(path, raw_path, route, libc::O_RDONLY)?;
    // Serialize cooperating RC writers, including requests arriving in different processes.
    let _parent_lock = DirectoryWriteLock::acquire(&parent)?;
    let dir = parent.as_raw_fd();
    let (original, before, source) = match open_at(dir, &name, libc::O_RDONLY, 0) {
        Err(error) if error.kind() == io::ErrorKind::NotFound && expected == "missing" => {
            (String::new(), None, None)
        }
        Err(error) if error.kind() == io::ErrorKind::NotFound => return Err(FileError::Changed),
        Err(error) => return Err(error.into()),
        Ok(_) if expected == "missing" => return Err(FileError::Changed),
        Ok(file) => {
            let (text, metadata) = read_file(file.try_clone()?)?;
            if hash(&text) != expected {
                return Err(FileError::Changed);
            }
            (text, Some(metadata), Some(file))
        }
    };
    let edited = edit(&original)?;
    if edited.len() > FILE_LIMIT {
        return Err(FileError::TooLarge);
    }
    let digest = hash(&edited);
    if let Some(source) = source.as_ref().filter(|_| edited == original) {
        if let Some(route) = root_control(route) {
            validate_control_reader(route, source)?;
            // The app supplied an exclusive stage for this request even when
            // its guarded edit turns out to be a no-op.
            drop(StagedFile::for_publication(&parent, Some(route))?);
        }
        return Ok(digest);
    }
    check_deadline(deadline)?;
    let mut staged = StagedFile::for_publication(&parent, route)?;
    staged.file.write_all(edited.as_bytes())?;
    stage_metadata(route, source.as_ref().zip(before.as_ref()), &staged.file)?;
    staged.file.sync_all()?;
    check_directory(
        route,
        &parent,
        path.parent().ok_or(FileError::WrongFileType)?,
    )?;
    if let Some(before) = before {
        commit_replacement(&parent, staged, &name, &before, deadline)?;
    } else {
        commit_missing(&parent, staged, &name, deadline)?;
    }
    Ok(digest)
}

fn commit_replacement(
    directory: &File,
    mut staged: StagedFile<'_>,
    name: &CStr,
    before: &Metadata,
    deadline: u64,
) -> Result<(), FileError> {
    let dir = directory.as_raw_fd();
    // Anonymous staging materializes a source name only after approval. The
    // fallback already has one; both paths use the same guarded rename.
    staged.ensure_named()?;
    // This is an optimistic guard, not compare-by-hash-and-swap. The directory
    // lock serializes cooperating helpers; unrelated writers can still race
    // after this metadata check. Preserve the existing replacement semantics.
    let current = open_at(dir, name, libc::O_RDONLY, 0)
        .map_err(|_| FileError::Changed)?
        .metadata()?;
    if !same_metadata(before, &current) {
        return Err(FileError::Changed);
    }
    check_deadline(deadline)?;
    if unsafe {
        libc::renameat(
            dir,
            staged.name.as_ref().unwrap().as_ptr(),
            dir,
            name.as_ptr(),
        )
    } != 0
    {
        return Err(io::Error::last_os_error().into());
    }
    // The staging name is gone. Avoid unlinking a future, unrelated entry at that name.
    staged.name = None;
    sync_committed_directory(directory)
}

fn commit_missing(
    directory: &File,
    mut staged: StagedFile<'_>,
    name: &CStr,
    deadline: u64,
) -> Result<(), FileError> {
    check_deadline(deadline)?;
    // Both paths atomically preserve any independently created entry, including
    // a symlink. The named fallback does not depend on hard-link support.
    let dir = directory.as_raw_fd();
    staged.validate_named()?;
    let published = if let Some(stage_name) = &staged.name {
        if unsafe {
            libc::syscall(
                libc::SYS_renameat2,
                dir,
                stage_name.as_ptr(),
                dir,
                name.as_ptr(),
                1u32,
            )
        } != 0
        {
            Err(io::Error::last_os_error())
        } else {
            Ok(())
        }
    } else {
        staged.link(dir, name)
    };
    if let Err(error) = published {
        if error.kind() == io::ErrorKind::AlreadyExists {
            return Err(FileError::Changed);
        }
        return Err(error.into());
    }
    staged.name = None;
    sync_committed_directory(directory)
}

fn sync_committed_directory(directory: &File) -> Result<(), FileError> {
    // Publication has already happened. Do not return Io/Expired/Changed or
    // attempt a rollback: the caller must reconcile the visible destination,
    // and must not assume it is unchanged or automatically replay the write.
    directory
        .sync_all()
        .map_err(|_| FileError::CommittedDurabilityUnknown)
}

fn preserve_metadata(source: &File, metadata: &Metadata, stage: &File) -> Result<(), FileError> {
    // Replacing a multiply linked inode would split its aliases. Privileged bits are unsafe to copy onto new content.
    if metadata.nlink() != 1 || metadata.mode() & 0o6000 != 0 {
        return Err(FileError::MetadataUnsupported);
    }
    let stage_info = stage.metadata()?;
    let fd = stage.as_raw_fd();
    if (stage_info.uid(), stage_info.gid()) != (metadata.uid(), metadata.gid())
        && unsafe { libc::fchown(fd, metadata.uid(), metadata.gid()) } != 0
    {
        return Err(io::Error::last_os_error().into());
    }
    if unsafe { libc::fchmod(fd, metadata.mode() & 0o1777) } != 0 {
        return Err(io::Error::last_os_error().into());
    }
    if xattrs(source.as_raw_fd())? != xattrs(fd)? {
        return Err(FileError::MetadataUnsupported);
    }
    Ok(())
}

fn xattrs(fd: RawFd) -> Result<Vec<(Vec<u8>, Vec<u8>)>, FileError> {
    let mut names = vec![0u8; 8192];
    let count = unsafe { libc::flistxattr(fd, names.as_mut_ptr().cast(), names.len()) };
    if count < 0 {
        return match io::Error::last_os_error().raw_os_error() {
            Some(libc::EOPNOTSUPP) => Ok(Vec::new()),
            _ => Err(FileError::MetadataUnsupported),
        };
    }
    let mut attrs = Vec::new();
    for name in names[..count as usize].split_inclusive(|byte| *byte == 0) {
        let name = CStr::from_bytes_with_nul(name).map_err(|_| FileError::MetadataUnsupported)?;
        let mut value = vec![0u8; 8192];
        let count =
            unsafe { libc::fgetxattr(fd, name.as_ptr(), value.as_mut_ptr().cast(), value.len()) };
        if count < 0 {
            return Err(FileError::MetadataUnsupported);
        }
        value.truncate(count as usize);
        attrs.push((name.to_bytes().to_vec(), value));
    }
    attrs.sort_unstable();
    Ok(attrs)
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::fs;
    use std::os::unix::fs::{PermissionsExt, symlink};
    use std::path::PathBuf;

    struct Sandbox(PathBuf);
    impl Sandbox {
        fn new() -> Self {
            let scratch = Path::new(env!("CARGO_MANIFEST_DIR")).join("../../.tmp");
            fs::create_dir_all(&scratch).unwrap();
            Self::in_directory(&scratch)
        }

        fn in_directory(scratch: &Path) -> Self {
            let path = scratch.canonicalize().unwrap().join(format!(
                "file-helper-test-{:016x}",
                getrandom::u64().unwrap()
            ));
            fs::create_dir(&path).unwrap();
            Self(path)
        }
        fn path(&self, name: &str) -> String {
            self.0.join(name).into_os_string().into_string().unwrap()
        }
    }
    impl Drop for Sandbox {
        fn drop(&mut self) {
            fs::remove_dir_all(&self.0).unwrap();
        }
    }

    fn run(file: FileRequest) -> FileResult {
        execute(HelperRequest {
            file_route: None,
            uid: unsafe { libc::geteuid() },
            deadline: u64::MAX,
            file,
        })
        .unwrap()
    }

    fn context(path: String, offset: Option<usize>, expected_sha256: Option<String>) -> FileResult {
        run(FileRequest::Context {
            path,
            offset,
            limit: Some(13),
            expected_sha256,
        })
    }

    #[test]
    fn context_walks_nearest_git_root_and_pages_overrides_in_order() {
        let sandbox = Sandbox::in_directory(&std::env::temp_dir());
        let path = sandbox.path("repo/src/nested");
        fs::create_dir_all(&path).unwrap();
        fs::write(sandbox.path("AGENTS.md"), "outside").unwrap();
        fs::write(sandbox.path("repo/.git"), "gitdir: elsewhere").unwrap();
        fs::write(sandbox.path("repo/AGENTS.md"), "root").unwrap();
        fs::write(sandbox.path("repo/src/AGENTS.md"), "shadowed").unwrap();
        fs::write(sandbox.path("repo/src/AGENTS.override.md"), "override😀").unwrap();
        fs::write(sandbox.path("repo/src/nested/AGENTS.md"), "leaf").unwrap();

        let first = context(path.clone(), None, None);
        let snapshot = first.sha256.clone();
        let mut text = first.text.unwrap();
        let mut next = first.next_offset;
        while let Some(offset) = next {
            let page = context(path.clone(), Some(offset), snapshot.clone());
            assert_eq!(page.sha256, snapshot);
            text.push_str(&page.text.unwrap());
            next = page.next_offset;
        }
        assert_eq!(
            text,
            format!(
                "## {}\n\nroot\n\n## {}\n\noverride😀\n\n## {}\n\nleaf\n\n",
                sandbox.path("repo/AGENTS.md"),
                sandbox.path("repo/src/AGENTS.override.md"),
                sandbox.path("repo/src/nested/AGENTS.md"),
            )
        );

        fs::create_dir(sandbox.path("repo/src/.git")).unwrap();
        let error = context(path.clone(), first.next_offset, snapshot);
        assert_eq!(error.error, Some(FileError::Changed));
        fs::remove_file(sandbox.path("repo/src/nested/AGENTS.md")).unwrap();
        assert!(
            project_context(Path::new(&path), None, u64::MAX)
                .unwrap()
                .contains("override😀")
        );
        assert!(
            !project_context(Path::new(&path), None, u64::MAX)
                .unwrap()
                .contains("root")
        );
    }

    #[test]
    fn context_without_git_reads_only_cwd_and_rejects_unreadable_sources() {
        let sandbox = Sandbox::in_directory(&std::env::temp_dir());
        // Bound discovery to the fixture even when TMPDIR is inside a checkout.
        let route = HelperRoute {
            root: sandbox.path(""), scope: "control".into(),
            owner_uid: unsafe { libc::geteuid() }, owner_gid: unsafe { libc::getegid() },
            scratch: None,
        };
        let path = sandbox.path("cwd");
        fs::create_dir(&path).unwrap();
        fs::write(sandbox.path("AGENTS.md"), "parent").unwrap();
        fs::write(sandbox.path("cwd/AGENTS.md"), "local").unwrap();
        assert_eq!(
            project_context(Path::new(&path), Some(&route), u64::MAX).unwrap(),
            format!("## {}\n\nlocal\n\n", sandbox.path("cwd/AGENTS.md"))
        );

        let override_path = sandbox.path("cwd/AGENTS.override.md");
        fs::write(&override_path, "secret").unwrap();
        fs::set_permissions(&override_path, std::fs::Permissions::from_mode(0)).unwrap();
        if unsafe { libc::geteuid() } != 0 {
            assert_eq!(
                context(path.clone(), None, None).error,
                Some(FileError::PermissionDenied)
            );
        }
        fs::remove_file(&override_path).unwrap();
        symlink(sandbox.path("AGENTS.md"), &override_path).unwrap();
        assert_eq!(
            context(path.clone(), None, None).error,
            Some(FileError::WrongFileType)
        );
        fs::remove_file(override_path).unwrap();
        fs::remove_file(sandbox.path("cwd/AGENTS.md")).unwrap();
        assert_eq!(project_context(Path::new(&path), Some(&route), u64::MAX).unwrap(), "");

        fs::create_dir(sandbox.path("alternate")).unwrap();
        fs::rename(&path, sandbox.path("old")).unwrap();
        symlink(sandbox.path("alternate"), &path).unwrap();
        assert_eq!(
            context(path, None, None).error,
            Some(FileError::WrongFileType)
        );
    }

    #[test]
    fn pages_text_at_utf8_boundaries_and_lists_sorted_names() {
        let sandbox = Sandbox::new();
        let path = sandbox.path("b");
        let source = "ab😀z\r\n";
        fs::write(&path, source).unwrap();
        symlink(&path, sandbox.path("a")).unwrap();
        let page = run(FileRequest::Read {
            path: path.clone(),
            offset: None,
            limit: Some(4),
        });
        assert_eq!(
            (page.text.as_deref(), page.next_offset),
            (Some("ab"), Some(2))
        );
        assert_eq!(page.sha256, Some(hash(source)));
        let page = run(FileRequest::Read {
            path: path.clone(),
            offset: Some(2),
            limit: Some(4),
        });
        assert_eq!(
            (page.text.as_deref(), page.next_offset),
            (Some("😀"), Some(6))
        );
        let page = run(FileRequest::Read {
            path,
            offset: Some(3),
            limit: None,
        });
        assert_eq!(page.error, Some(FileError::InvalidOffset));
        let page = run(FileRequest::List {
            path: sandbox.path(""),
            offset: None,
            limit: Some(1),
        });
        let entries = page.entries.unwrap();
        assert_eq!(
            (
                entries[0].name.as_str(),
                entries[0].kind.as_str(),
                page.next_offset
            ),
            ("a", "symlink", Some(1))
        );
        let page = run(FileRequest::List {
            path: sandbox.path(""),
            offset: Some(1),
            limit: Some(1),
        });
        assert_eq!(
            (page.entries.unwrap()[0].name.as_str(), page.next_offset),
            ("b", None)
        );
        let page = run(FileRequest::Read {
            path: sandbox.path("a"),
            offset: None,
            limit: None,
        });
        assert_eq!(page.error, Some(FileError::WrongFileType));
    }

    #[test]
    fn write_lock_releases_while_an_inherited_descriptor_stays_open() {
        let sandbox = Sandbox::new();
        let directory = open_directory(&sandbox.0, 0).unwrap();
        let competing = open_directory(&sandbox.0, 0).unwrap();
        let lock = DirectoryWriteLock::acquire(&directory).unwrap();
        let inherited = directory.try_clone().unwrap();
        assert!(matches!(
            DirectoryWriteLock::acquire(&competing),
            Err(FileError::Busy)
        ));

        drop(lock);
        drop(directory);
        let _competing_lock = DirectoryWriteLock::acquire(&competing).unwrap();
        drop(inherited);
    }

    fn scratch_binding(directory: &File, name: &str, file: &File) -> AppScratch {
        let parent = directory.metadata().unwrap();
        let inode = file.metadata().unwrap();
        AppScratch {
            name: name.into(),
            parent_dev: parent.dev(),
            parent_ino: parent.ino(),
            dev: inode.dev(),
            ino: inode.ino(),
        }
    }

    #[test]
    fn scratch_wire_is_private_to_root_control_publication() {
        let root = "/data/user/0/app.smallthingz.control/files";
        let mut route = HelperRoute {
            scope: "control".into(),
            root: root.into(),
            owner_uid: 10123,
            owner_gid: 10123,
            scratch: None,
        };
        let write = FileRequest::Write {
            path: format!("{root}/note"),
            text: "new".into(),
            expected_sha256: "missing".into(),
        };
        assert!(route.validate(&write, 0).is_err());
        assert!(route.validate(&write, 10123).is_ok());
        let valid = ".rc-file-0123456789abcdef0123456789abcdef";
        route.scratch = Some(AppScratch {
            name: valid.into(),
            parent_dev: 1,
            parent_ino: 2,
            dev: 1,
            ino: 3,
        });
        assert!(route.validate(&write, 0).is_ok());
        assert!(route.validate(&write, 10123).is_err());
        let delete = FileRequest::Delete {
            path: write.path().into(),
            expected_sha256: hash("old"),
        };
        assert!(route.validate(&delete, 0).is_err());
        for name in ["../x", ".rc-file-ABCD", "note"] {
            route.scratch.as_mut().unwrap().name = name.into();
            assert!(route.validate(&write, 0).is_err());
        }
    }

    #[test]
    fn app_scratch_publication_keeps_the_verified_inode_for_text_and_binary() {
        for binary_upload in [false, true] {
            let sandbox = Sandbox::new();
            let directory = open_directory(&sandbox.0, 0).unwrap();
            let name = ".rc-file-0123456789abcdef0123456789abcdef";
            let pinned = open_at(
                directory.as_raw_fd(),
                &CString::new(name).unwrap(),
                libc::O_CREAT | libc::O_EXCL | libc::O_RDWR,
                0o600,
            )
            .unwrap();
            let binding = scratch_binding(&directory, name, &pinned);
            let inode = pinned.metadata().unwrap();
            let route = HelperRoute {
                scope: "control".into(),
                root: sandbox.0.to_str().unwrap().into(),
                owner_uid: inode.uid(),
                owner_gid: inode.gid(),
                scratch: Some(binding),
            };
            let mut stage =
                StagedFile::open_app_scratch(&directory, &route, route.scratch.as_ref().unwrap())
                    .unwrap();
            let bytes: &[u8] = if binary_upload { &[0, 255, 1] } else { b"text" };
            if binary_upload {
                let mut frame = (bytes.len() as u32).to_be_bytes().to_vec();
                frame.extend_from_slice(bytes);
                frame.extend_from_slice(&0u32.to_be_bytes());
                frame.extend_from_slice(&Sha256::digest(bytes));
                binary::receive(
                    &mut frame.as_slice(),
                    &mut stage.file,
                    MAX_TRANSFER_BYTES,
                    u64::MAX,
                )
                .unwrap();
            } else {
                stage.file.write_all(bytes).unwrap();
            }
            stage.file.sync_all().unwrap();
            let dest = c"published";
            if binary_upload {
                fs::write(sandbox.path("published"), "old").unwrap();
                let before = fs::metadata(sandbox.path("published")).unwrap();
                commit_replacement(&directory, stage, dest, &before, u64::MAX).unwrap();
            } else {
                commit_missing(&directory, stage, dest, u64::MAX).unwrap();
            }
            let result = fs::metadata(sandbox.path("published")).unwrap();
            assert_eq!((result.dev(), result.ino()), (inode.dev(), inode.ino()));
            assert_eq!(fs::read(sandbox.path("published")).unwrap(), bytes);
            assert!(!sandbox.0.join(name).exists());
        }
    }

    #[test]
    fn app_scratch_rejects_invalid_binding_before_modifying_an_inode() {
        let sandbox = Sandbox::new();
        let directory = open_directory(&sandbox.0, 0).unwrap();
        let name = ".rc-file-0123456789abcdef0123456789abcdef";
        let path = sandbox.0.join(name);
        let pinned = open_at(
            directory.as_raw_fd(),
            &CString::new(name).unwrap(),
            libc::O_CREAT | libc::O_EXCL | libc::O_RDWR,
            0o600,
        )
        .unwrap();
        let inode = pinned.metadata().unwrap();
        let mut route = HelperRoute {
            scope: "control".into(),
            root: sandbox.0.to_str().unwrap().into(),
            owner_uid: inode.uid(),
            owner_gid: inode.gid(),
            scratch: None,
        };
        let mut binding = scratch_binding(&directory, name, &pinned);
        let rejected = |route: &HelperRoute, binding: &AppScratch| {
            assert!(StagedFile::open_app_scratch(&directory, route, binding).is_err())
        };
        binding.parent_ino ^= 1;
        rejected(&route, &binding);
        binding.parent_ino ^= 1;
        binding.ino ^= 1;
        rejected(&route, &binding);
        binding.ino ^= 1;
        route.owner_uid ^= 1;
        rejected(&route, &binding);
        route.owner_uid ^= 1;
        pinned
            .set_permissions(fs::Permissions::from_mode(0o640))
            .unwrap();
        rejected(&route, &binding);
        pinned
            .set_permissions(fs::Permissions::from_mode(0o600))
            .unwrap();
        fs::hard_link(&path, sandbox.path("alias")).unwrap();
        rejected(&route, &binding);
        fs::remove_file(sandbox.path("alias")).unwrap();
        fs::write(&path, "keep").unwrap();
        rejected(&route, &binding);
        fs::rename(&path, sandbox.path("original")).unwrap();
        symlink(sandbox.path("original"), &path).unwrap();
        rejected(&route, &binding);
        assert_eq!(fs::read(&path).unwrap(), b"keep");
    }

    #[test]
    fn private_reader_rejects_foreign_owned_or_owner_unreadable_file() {
        let scratch = Sandbox::new();
        let file = File::create(scratch.path("item")).unwrap();
        let uid = file.metadata().unwrap().uid();
        let mut route = HelperRoute {
            scope: "control".into(),
            root: scratch.0.to_str().unwrap().into(),
            owner_uid: uid ^ 1,
            owner_gid: uid,
            scratch: None,
        };
        assert_eq!(
            validate_control_reader(&route, &file),
            Err(FileError::MetadataUnsupported)
        );
        route.owner_uid = uid;
        file.set_permissions(fs::Permissions::from_mode(0o200))
            .unwrap();
        assert_eq!(
            validate_control_reader(&route, &file),
            Err(FileError::MetadataUnsupported)
        );
    }

    #[test]
    fn private_scope_accepts_only_selected_control_package() {
        for (suffix, allowed) in [
            ("", true),
            (".diagnostic", true),
            (".uiqa.cloud", true),
            (".uiqa", false),
        ] {
            let root = format!("/data/user/0/app.smallthingz.control{suffix}/files");
            let route = HelperRoute {
                scope: "control".into(),
                root: root.clone(),
                owner_uid: 10123,
                owner_gid: 10123,
                scratch: Some(AppScratch {
                    name: format!(".rc-file-{}", "0".repeat(32)),
                    parent_dev: 1,
                    parent_ino: 2,
                    dev: 1,
                    ino: 3,
                }),
            };
            let write = |path| FileRequest::Write {
                path,
                text: "value".into(),
                expected_sha256: "missing".into(),
            };
            assert_eq!(
                route.validate(&write(format!("{root}/item")), 0).is_ok(),
                allowed
            );
            if !suffix.is_empty() {
                assert!(
                    route
                        .validate(
                            &write("/data/user/0/app.smallthingz.control/files/item".into()),
                            0
                        )
                        .is_err()
                );
            }
        }
    }

    #[test]
    fn scoped_context_stops_at_media_boundary() {
        let sandbox = Sandbox::new();
        let media = sandbox.0.join("Android/media");
        fs::create_dir_all(&media).unwrap();
        fs::create_dir(sandbox.0.join("Android/.git")).unwrap();
        fs::write(sandbox.0.join("Android/AGENTS.md"), "outside").unwrap();
        fs::write(media.join("AGENTS.md"), "inside").unwrap();
        let route = HelperRoute {
            scope: "shared".into(),
            root: sandbox.path("").trim_end_matches('/').to_owned(),
            owner_uid: 10123,
            owner_gid: 10123,
            scratch: None,
        };
        let context = project_context(&media, Some(&route), u64::MAX).unwrap();
        assert!(context.contains("inside"));
        assert!(!context.contains("outside"));
        symlink(&sandbox.0, media.join("alias")).unwrap();
        assert!(context_directories(&media.join("alias"), Some(&route), u64::MAX).is_err());
    }

    #[test]
    fn scoped_helper_binds_authority_to_operation_and_destination() {
        let route = HelperRoute {
            scope: "shared".into(),
            root: "/storage/emulated/0".into(),
            owner_uid: 10123,
            owner_gid: 10123,
            scratch: None,
        };
        let delete = |relative: &str| FileRequest::Delete {
            path: format!("/storage/emulated/0/{relative}"),
            expected_sha256: hash("data"),
        };
        assert!(route.validate(&delete("Android/media/item"), 0).is_ok());
        for path in [
            "Android",
            "ANDROID/data/item",
            "Android/obb/item",
            "../item",
        ] {
            assert!(route.validate(&delete(path), 0).is_err());
        }
        let read = FileRequest::Read {
            path: format!("{}/item", route.root),
            offset: None,
            limit: None,
        };
        assert!(route.validate(&read, 0).is_err());
        assert!(route.validate(&read, 10123).is_ok());
        let forged = HelperRoute {
            root: "/".into(),
            ..route
        };
        assert!(forged.validate(&delete("item"), 0).is_err());
    }

    #[test]
    fn deletion_requires_matching_bytes_and_a_physical_regular_file() {
        use std::os::unix::fs::symlink;
        let scratch = Sandbox::new();
        let path = scratch.path("payload");
        let bytes = [0xff, 0, 1];
        std::fs::write(&path, bytes).unwrap();
        let digest = format!("{:x}", Sha256::digest(bytes));
        let delete = |path: String, expected_sha256: String| {
            run(FileRequest::Delete {
                path,
                expected_sha256,
            })
        };
        assert_eq!(
            delete(path.clone(), hash("stale")).error,
            Some(FileError::Changed)
        );
        let link = scratch.path("link");
        symlink(&path, &link).unwrap();
        assert_eq!(
            delete(link, digest.clone()).error,
            Some(FileError::WrongFileType)
        );
        let alias = scratch.path("alias");
        symlink(Path::new(&path).parent().unwrap(), &alias).unwrap();
        assert_eq!(
            delete(format!("{alias}/payload"), digest.clone()).error,
            Some(FileError::Changed)
        );
        assert_eq!(
            delete(path.clone(), digest.clone()).sha256,
            Some(digest.clone())
        );
        assert_eq!(delete(path, digest).error, Some(FileError::NotFound));
    }

    #[test]
    fn guarded_write_and_patch_preserve_unrelated_bytes_and_mode() {
        let sandbox = Sandbox::new();
        let path = sandbox.path("script '$(literal)'.txt");
        let initial = "prefix\r\nold\n尾部\0";
        let create = |text: &str| {
            run(FileRequest::Write {
                path: path.clone(),
                text: text.into(),
                expected_sha256: "missing".into(),
            })
        };
        let digest = hash(initial);
        assert_eq!(create(initial).sha256, Some(digest.clone()));
        fs::set_permissions(&path, fs::Permissions::from_mode(0o1640)).unwrap();
        assert_eq!(create("clobber").error, Some(FileError::Changed));
        let patch = |context: &str, expected: String| {
            run(FileRequest::Patch {
                path: path.clone(),
                old_text: context.into(),
                new_text: "new '😀'\r\n".into(),
                expected_sha256: expected,
            })
        };
        assert_eq!(
            patch("missing", digest.clone()).error,
            Some(FileError::ContextMissing)
        );
        assert_eq!(
            patch("old\n", hash("stale")).error,
            Some(FileError::Changed)
        );
        assert_eq!(fs::read_to_string(&path).unwrap(), initial);
        let updated = "prefix\r\nnew '😀'\r\n尾部\0";
        assert_eq!(patch("old\n", digest).sha256, Some(hash(updated)));
        assert_eq!(fs::read_to_string(&path).unwrap(), updated);
        assert_eq!(fs::metadata(&path).unwrap().mode() & 0o7777, 0o1640);
        assert_eq!(fs::read_dir(&sandbox.0).unwrap().count(), 1);
    }

    #[test]
    fn android_application_staging_skips_anonymous_for_each_profile() {
        let sandbox = Sandbox::new();
        let directory = open_directory(&sandbox.0, 0).unwrap();
        for user in [0, 1, 10] {
            for app_id in [10_000, 10_533, 19_999] {
                let stage = StagedFile::create_for_identity(
                    &directory,
                    true,
                    user * 100_000 + app_id,
                    || panic!("Android application staging must not attempt O_TMPFILE"),
                )
                .unwrap();
                assert!(stage.name.is_some());
                assert_eq!(stage.file.metadata().unwrap().nlink(), 1);
                assert_eq!(stage.file.metadata().unwrap().mode() & 0o777, 0o600);
                assert_eq!(fs::read_dir(&sandbox.0).unwrap().count(), 1);
                drop(stage);
                assert_eq!(fs::read_dir(&sandbox.0).unwrap().count(), 0);
            }
        }
    }

    #[test]
    fn other_platforms_and_android_non_application_ids_keep_anonymous_attempt() {
        let sandbox = Sandbox::new();
        let directory = open_directory(&sandbox.0, 0).unwrap();
        for android in [false, true] {
            for user in [0, 1, 10] {
                for app_id in [
                    0, 1_000, 2_000, 9_999, 10_000, 10_533, 19_999, 20_000, 99_000,
                ] {
                    if android && (10_000..20_000).contains(&app_id) {
                        continue;
                    }
                    let mut calls = 0;
                    let outcome = StagedFile::create_for_identity(
                        &directory,
                        android,
                        user * 100_000 + app_id,
                        || {
                            calls += 1;
                            Err(io::Error::from_raw_os_error(libc::EACCES))
                        },
                    );
                    assert!(matches!(outcome, Err(FileError::PermissionDenied)));
                    assert_eq!(calls, 1);
                    assert_eq!(fs::read_dir(&sandbox.0).unwrap().count(), 0);
                }
            }
        }
    }

    #[test]
    fn named_staging_permission_denial_is_not_retried_or_reclassified() {
        let sandbox = Sandbox::new();
        let directory = open_directory(&sandbox.0, 0).unwrap();
        for errno in [libc::EACCES, libc::EPERM] {
            let mut calls = 0;
            // Inject at the named-create syscall boundary so this negative
            // control remains meaningful even when the test runner is root.
            let outcome = StagedFile::create_named_with(&directory, |_| {
                calls += 1;
                Err(io::Error::from_raw_os_error(errno))
            });
            assert!(matches!(outcome, Err(FileError::PermissionDenied)));
            assert_eq!(calls, 1);
            assert!(!anonymous_staging_unsupported(
                &io::Error::from_raw_os_error(errno)
            ));
            assert_eq!(fs::read_dir(&sandbox.0).unwrap().count(), 0);
        }
    }

    #[test]
    fn staging_is_anonymous_until_publication() {
        let sandbox = Sandbox::new();
        let directory = open_directory(&sandbox.0, 0).unwrap();
        let mut stage = StagedFile::create_with(&directory, || {
            open_at(
                directory.as_raw_fd(),
                c".",
                libc::O_TMPFILE | libc::O_WRONLY,
                0o600,
            )
        })
        .unwrap();
        stage.file.write_all(b"not approved").unwrap();
        assert_eq!(stage.file.metadata().unwrap().nlink(), 0);
        assert_eq!(fs::read_dir(&sandbox.0).unwrap().count(), 0);
        drop(stage);
        assert_eq!(fs::read_dir(&sandbox.0).unwrap().count(), 0);
    }

    #[test]
    fn post_commit_sync_failure_reports_changed_destination_without_rollback() {
        for (named, replace) in [(false, false), (false, true), (true, false), (true, true)] {
            let sandbox = Sandbox::new();
            let path = sandbox.path("destination");
            let before = replace.then(|| {
                fs::write(&path, b"original").unwrap();
                fs::metadata(&path).unwrap()
            });
            // O_PATH permits openat/linkat/renameat but fsync deterministically
            // fails with EBADF. Exercise the real post-publication error path,
            // without a production fault-injection switch or a mocked commit.
            let directory = open_directory(&sandbox.0, libc::O_PATH).unwrap();
            let mut stage = if named {
                StagedFile::create_with(&directory, || {
                    Err(io::Error::from_raw_os_error(libc::EOPNOTSUPP))
                })
            } else {
                StagedFile::create(&directory)
            }
            .unwrap();
            stage.file.write_all(b"committed").unwrap();
            stage.file.sync_all().unwrap();
            let outcome = if let Some(before) = before {
                commit_replacement(&directory, stage, c"destination", &before, u64::MAX)
            } else {
                commit_missing(&directory, stage, c"destination", u64::MAX)
            };
            assert_eq!(outcome, Err(FileError::CommittedDurabilityUnknown));
            assert_eq!(fs::read(&path).unwrap(), b"committed");
            assert_eq!(fs::read_dir(&sandbox.0).unwrap().count(), 1);
        }
    }

    #[test]
    fn expired_commit_leaves_original_and_no_named_stage() {
        for (named, replace) in [(false, false), (false, true), (true, false), (true, true)] {
            let sandbox = Sandbox::new();
            let path = sandbox.path("destination");
            let before = replace.then(|| {
                fs::write(&path, b"original").unwrap();
                fs::metadata(&path).unwrap()
            });
            let directory = open_directory(&sandbox.0, 0).unwrap();
            let mut stage = if named {
                StagedFile::create_with(&directory, || {
                    Err(io::Error::from_raw_os_error(libc::EOPNOTSUPP))
                })
            } else {
                StagedFile::create(&directory)
            }
            .unwrap();
            stage.file.write_all(b"expired").unwrap();
            stage.file.sync_all().unwrap();
            let outcome = if let Some(before) = before {
                commit_replacement(&directory, stage, c"destination", &before, 0)
            } else {
                commit_missing(&directory, stage, c"destination", 0)
            };
            assert_eq!(outcome, Err(FileError::Expired));
            if replace {
                assert_eq!(fs::read(&path).unwrap(), b"original");
            }
            assert_eq!(
                fs::read_dir(&sandbox.0).unwrap().count(),
                usize::from(replace)
            );
        }
    }

    #[test]
    fn linked_stage_cleanup_does_not_delete_an_unrelated_replacement() {
        let sandbox = Sandbox::new();
        let directory = open_directory(&sandbox.0, 0).unwrap();
        let mut stage = StagedFile::create(&directory).unwrap();
        stage.ensure_named().unwrap();
        let path = sandbox.path(stage.name.as_ref().unwrap().to_str().unwrap());
        fs::remove_file(&path).unwrap();
        fs::write(&path, b"unrelated").unwrap();
        drop(stage);
        assert_eq!(fs::read(&path).unwrap(), b"unrelated");
    }

    #[test]
    fn unsupported_anonymous_staging_uses_named_creation_and_cleans_up_on_drop() {
        let sandbox = Sandbox::new();
        let directory = open_directory(&sandbox.0, 0).unwrap();
        for errno in [
            libc::EOPNOTSUPP,
            libc::EINVAL,
            libc::EISDIR,
            libc::ENOSYS,
            libc::ENOENT,
        ] {
            let mut stage =
                StagedFile::create_with(&directory, || Err(io::Error::from_raw_os_error(errno)))
                    .unwrap();
            assert!(stage.name.is_some());
            stage.file.write_all(b"not approved").unwrap();
            assert_eq!(stage.file.metadata().unwrap().nlink(), 1);
            assert_eq!(stage.file.metadata().unwrap().mode() & 0o777, 0o600);
            assert_eq!(fs::read_dir(&sandbox.0).unwrap().count(), 1);
            drop(stage);
            assert_eq!(fs::read_dir(&sandbox.0).unwrap().count(), 0);
        }
        for (errno, expected) in [
            (libc::EIO, FileError::Io),
            (libc::EACCES, FileError::PermissionDenied),
            (libc::ENOSPC, FileError::Io),
        ] {
            let outcome =
                StagedFile::create_with(&directory, || Err(io::Error::from_raw_os_error(errno)));
            assert!(matches!(outcome, Err(error) if error == expected));
            assert_eq!(fs::read_dir(&sandbox.0).unwrap().count(), 0);
        }
    }

    #[test]
    fn replaced_named_stage_is_neither_published_nor_removed() {
        for replace in [false, true] {
            let sandbox = Sandbox::new();
            let directory = open_directory(&sandbox.0, 0).unwrap();
            let before = replace.then(|| {
                fs::write(sandbox.path("destination"), b"original").unwrap();
                fs::metadata(sandbox.path("destination")).unwrap()
            });
            let stage = StagedFile::create_with(&directory, || {
                Err(io::Error::from_raw_os_error(libc::EOPNOTSUPP))
            })
            .unwrap();
            let path = sandbox.path(stage.name.as_ref().unwrap().to_str().unwrap());
            fs::remove_file(&path).unwrap();
            fs::write(&path, b"unrelated").unwrap();
            let outcome = if let Some(before) = before {
                commit_replacement(&directory, stage, c"destination", &before, u64::MAX)
            } else {
                commit_missing(&directory, stage, c"destination", u64::MAX)
            };
            assert_eq!(outcome, Err(FileError::Changed));
            assert_eq!(fs::read(&path).unwrap(), b"unrelated");
            if replace {
                assert_eq!(fs::read(sandbox.path("destination")).unwrap(), b"original");
            } else {
                assert!(!Path::new(&sandbox.path("destination")).exists());
            }
        }
    }

    #[test]
    fn rejects_overlapping_context_and_wrong_uid_before_writes() {
        let sandbox = Sandbox::new();
        let path = sandbox.path("input");
        fs::write(&path, "aaa").unwrap();
        let patch = FileRequest::Patch {
            path: path.clone(),
            old_text: "aa".into(),
            new_text: "edited".into(),
            expected_sha256: hash("aaa"),
        };
        let uid = unsafe { libc::geteuid() };
        assert!(
            execute(HelperRequest {
                file_route: None,
                uid: uid ^ 1,
                deadline: u64::MAX,
                file: patch.clone()
            })
            .is_none()
        );
        let expired = execute(HelperRequest {
            file_route: None,
            uid,
            deadline: 0,
            file: patch.clone(),
        })
        .unwrap();
        assert_eq!(expired.error, Some(FileError::Expired));
        assert_eq!(run(patch).error, Some(FileError::ContextAmbiguous));
        assert_eq!(fs::read_to_string(path).unwrap(), "aaa");
    }

    #[test]
    fn escaped_file_payloads_fit_their_transport_envelopes() {
        let path = format!("/{}", "\\".repeat(4095));
        let file = FileRequest::Patch {
            path,
            old_text: "\0".into(),
            new_text: "\0".repeat(TEXT_LIMIT - 1),
            expected_sha256: hash("\0"),
        };
        assert!(file.valid("termux"));
        let poll = serde_json::to_vec(&serde_json::json!({
            "request": {"id": "a".repeat(32), "target": "termux", "action": "file_op", "file": file}
        }))
        .unwrap();
        assert!((190_000..256 * 1024).contains(&poll.len()));
        let input = serde_json::to_string(
            &serde_json::json!({"uid": 10001, "deadline": u64::MAX, "file": file}),
        )
        .unwrap();
        assert!(input.len() + 1 < 256 * 1024);
        assert!((input.encode_utf16().count() + 1) * 2 < 500 * 1024);
        assert_eq!(
            serde_json::from_str::<HelperRequest>(&format!("{input}\n"))
                .unwrap()
                .file,
            file
        );

        let sandbox = Sandbox::new();
        for index in 0..LIST_LIMIT {
            fs::write(
                sandbox.path(&format!("{:02}{}", index, "\u{001f}".repeat(253))),
                "",
            )
            .unwrap();
        }
        let list = FileRequest::List {
            path: sandbox.path(""),
            offset: None,
            limit: Some(LIST_LIMIT),
        };
        let mut report = run(list.clone());
        report.uid = 10001;
        assert!(report.next_offset.is_some_and(
            |next| next < LIST_LIMIT && next == report.entries.as_ref().unwrap().len()
        ));
        assert!(report.valid(&list, "termux"));
        let observed = serde_json::to_string(&report).unwrap();
        assert!((24_000..32 * 1024).contains(&observed.len()));
        let binder = serde_json::to_string(&serde_json::json!({
            "uid": report.uid, "exit_code": 0, "output": observed + "\n", "truncated": false
        }))
        .unwrap();
        assert!(binder.encode_utf16().count() * 2 < 500 * 1024);
        let phone_result = serde_json::to_vec(&serde_json::json!({
            "session": "b".repeat(32), "id": "a".repeat(32), "outcome": "completed", "file_result": report
        })).unwrap();
        assert!(phone_result.len() < 32 * 1024);
    }

    #[test]
    fn read_uses_larger_pages_until_escaping_consumes_the_wire_budget() {
        let sandbox = Sandbox::new();
        let path = sandbox.path("text");
        let read = |limit| {
            run(FileRequest::Read {
                path: path.clone(),
                offset: None,
                limit,
            })
        };
        fs::write(&path, "😀".repeat(READ_LIMIT)).unwrap();
        assert_eq!(read(None).next_offset, Some(READ_DEFAULT));
        assert_eq!(read(Some(READ_LIMIT)).next_offset, Some(READ_LIMIT));
        fs::write(&path, "\0".repeat(READ_LIMIT)).unwrap();
        let result = read(Some(READ_LIMIT));
        let end = result.next_offset.unwrap();
        assert_eq!(end, PAYLOAD_WIRE_BUDGET / 6);
        assert_eq!(result.text.as_ref().unwrap().len(), end);
        let serialized = serde_json::to_vec(&serde_json::json!({
            "session": "b".repeat(32), "id": "a".repeat(32), "outcome": "completed", "file_result": result
        })).unwrap();
        assert!((28 * 1024..32 * 1024).contains(&serialized.len()));
    }
}
