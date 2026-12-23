//! Explicit PC routing and bounded PDF writes owned by the native request journal.
use base64::{Engine, engine::general_purpose::STANDARD};
use serde_json::{Value, json};
use sha2::{Digest, Sha256};
use std::{
    ffi::CString,
    fs::{self, File},
    io::{Read, Write},
    os::{
        fd::{AsRawFd, FromRawFd},
        unix::{ffi::OsStrExt, fs::MetadataExt},
    },
    path::{Component, Path, PathBuf},
};
type Result<T> = std::result::Result<T, String>;
const LIMIT: usize = 16 * 1024 * 1024;

pub fn pc_path(pc: &str, raw: &str, config: &Value) -> Result<PathBuf> {
    let path = Path::new(raw);
    if !path.is_absolute()
        || path.components().any(|c| matches!(c, Component::ParentDir))
        || raw.len() > 4096
    {
        return Err("Use an absolute path without parent traversal".into());
    }
    match pc {
        "main" => Ok(path.to_owned()),
        "dc-box" => {
            // Installation pins inspected bind mounts; nested mounts override their parent.
            let mounts = config["dc_box_mounts"]
                .as_array()
                .filter(|m| !m.is_empty() && m.len() <= 64)
                .ok_or("Native dc_box_mounts mapping is not configured")?;
            let mut selected = None;
            let mut prefixes = std::collections::HashSet::new();
            for mount in mounts {
                let prefix = Path::new(
                    mount["destination"]
                        .as_str()
                        .ok_or("Invalid mount destination")?,
                );
                if !prefix.is_absolute()
                    || prefix
                        .components()
                        .any(|c| matches!(c, Component::ParentDir))
                    || !prefixes.insert(prefix.to_owned())
                {
                    return Err("Invalid or duplicate mount destination".into());
                }
                if path.starts_with(prefix)
                    && selected.as_ref().is_none_or(|(old, _): &(&Path, &Value)| {
                        prefix.components().count() > old.components().count()
                    })
                {
                    selected = Some((prefix, mount));
                }
            }
            let (prefix, mount) = selected.ok_or("dc-box path has no configured bind mount")?;
            if mount["blocked"] == true {
                return Err("This dc-box mount is unavailable for browser file transfer".into());
            }
            let source = Path::new(mount["source"].as_str().ok_or("Invalid mount source")?);
            if !source.is_absolute()
                || source
                    .components()
                    .any(|c| matches!(c, Component::ParentDir))
            {
                return Err("Invalid mount source".into());
            }
            let root =
                fs::canonicalize(source).map_err(|_| "Configured dc-box mount is unavailable")?;
            let meta = fs::metadata(&root).map_err(|_| "Configured mount identity unavailable")?;
            if !meta.is_dir()
                || mount["device"].as_u64() != Some(meta.dev())
                || mount["inode"].as_u64() != Some(meta.ino())
            {
                return Err("Configured dc-box mount identity changed; inspect mounts before updating configuration".into());
            }
            let relative = path
                .strip_prefix(prefix)
                .map_err(|_| "Invalid dc-box path")?;
            let candidate = root.join(relative);
            let parent = fs::canonicalize(candidate.parent().ok_or("File parent required")?)
                .map_err(|_| "File parent unavailable")?;
            if !parent.starts_with(&root) {
                return Err("dc-box path escapes its configured bind mount".into());
            }
            Ok(parent.join(candidate.file_name().ok_or("File name required")?))
        }
        _ => Err("PC must be main or dc-box".into()),
    }
}

fn open_directory(path: &Path) -> Result<File> {
    if !path.is_absolute() {
        return Err("Absolute directory required".into());
    }
    let mut directory = File::open("/").map_err(|_| "Directory unavailable")?;
    for component in path.components() {
        if let Component::Normal(name) = component {
            let name = CString::new(name.as_bytes()).map_err(|_| "Invalid directory name")?;
            let fd = unsafe {
                libc::openat(
                    directory.as_raw_fd(),
                    name.as_ptr(),
                    libc::O_RDONLY | libc::O_DIRECTORY | libc::O_NOFOLLOW | libc::O_CLOEXEC,
                )
            };
            if fd < 0 {
                return Err("Output directory changed or contains a symlink".into());
            }
            directory = unsafe { File::from_raw_fd(fd) };
        } else if matches!(component, Component::ParentDir) {
            return Err("Parent traversal rejected".into());
        }
    }
    Ok(directory)
}

pub struct Destination {
    pub path: PathBuf,
    parent: File,
}
impl Destination {
    fn create_file(&self) -> Result<File> {
        let name = CString::new(
            self.path
                .file_name()
                .ok_or("Output name required")?
                .as_bytes(),
        )
        .map_err(|_| "Invalid output name")?;
        let fd = unsafe {
            libc::openat(
                self.parent.as_raw_fd(),
                name.as_ptr(),
                libc::O_WRONLY | libc::O_CREAT | libc::O_EXCL | libc::O_NOFOLLOW | libc::O_CLOEXEC,
                0o600,
            )
        };
        if fd < 0 {
            return Err(
                "Output creation failed; reconcile the explicit path before retrying".into(),
            );
        }
        Ok(unsafe { File::from_raw_fd(fd) })
    }
}
#[cfg(test)]
pub fn destination(args: &Value, config: &Value) -> Result<Destination> {
    output_destination(args, config, true)
}
pub fn output_destination(args: &Value, config: &Value, pdf: bool) -> Result<Destination> {
    let path = pc_path(
        args["output_pc"].as_str().ok_or("output_pc required")?,
        args["output_path"].as_str().ok_or("output_path required")?,
        config,
    )?;
    if pdf && path.extension().and_then(|s| s.to_str()) != Some("pdf") {
        return Err("PDF output must have a .pdf extension".into());
    }
    let parent = fs::canonicalize(path.parent().ok_or("File parent required")?)
        .map_err(|_| "Output parent must already exist")?;
    let path = parent.join(path.file_name().ok_or("File name required")?);
    let directory = open_directory(&parent)?;
    // Hold the validated directory across journaling/dispatch. Recheck routing after
    // opening so a replaced bind root cannot redirect the subsequent openat.
    let rechecked = pc_path(
        args["output_pc"].as_str().unwrap(),
        args["output_path"].as_str().unwrap(),
        config,
    )?;
    let rechecked_parent = fs::canonicalize(rechecked.parent().ok_or("Output parent required")?)
        .map_err(|_| "Output parent changed")?;
    let held = directory
        .metadata()
        .map_err(|_| "Output parent metadata unavailable")?;
    let named = fs::metadata(&rechecked_parent).map_err(|_| "Output parent changed")?;
    if rechecked_parent != parent || held.dev() != named.dev() || held.ino() != named.ino() {
        return Err("Output parent changed during validation".into());
    }
    match fs::symlink_metadata(&path) {
        Err(e) if e.kind() == std::io::ErrorKind::NotFound => Ok(Destination {
            path,
            parent: directory,
        }),
        _ => Err("Output already exists or is unavailable; never overwrite or replay".into()),
    }
}

fn sync_output(file: &File, parent: &File, path: &Path) -> Result<()> {
    file.sync_all()
        .map_err(|_| "Output sync failed; reconcile output")?;
    parent
        .sync_all()
        .map_err(|_| "Output directory sync failed; reconcile output")?;
    let held = file.metadata().map_err(|_| "Output identity unavailable")?;
    let named =
        fs::symlink_metadata(path).map_err(|_| "Output path changed; reconcile retained file")?;
    let held_parent = parent
        .metadata()
        .map_err(|_| "Output directory identity unavailable")?;
    let named_parent = fs::metadata(path.parent().ok_or("Output parent required")?)
        .map_err(|_| "Output directory changed")?;
    if !named.is_file()
        || held.dev() != named.dev()
        || held.ino() != named.ino()
        || held_parent.dev() != named_parent.dev()
        || held_parent.ino() != named_parent.ino()
    {
        return Err("Output path identity changed; reconcile retained file".into());
    }
    Ok(())
}

pub struct PdfOutput {
    file: File,
    path: PathBuf,
    parent: File,
    bytes: usize,
    chunks: u64,
    hash: Sha256,
    failure: Option<String>,
    sealed: bool,
}
impl PdfOutput {
    pub fn create(destination: &Destination) -> Result<Self> {
        let parent = destination
            .parent
            .try_clone()
            .map_err(|_| "Output directory unavailable")?;
        let file = destination.create_file()?;
        Ok(Self {
            file,
            path: destination.path.clone(),
            parent,
            bytes: 0,
            chunks: 0,
            hash: Sha256::new(),
            failure: None,
            sealed: false,
        })
    }
    pub fn chunk(&mut self, value: &Value) {
        if self.failure.is_some() || self.sealed {
            return;
        }
        if let Err(e) = self.write_chunk(value) {
            self.failure = Some(e);
        }
    }
    fn write_chunk(&mut self, value: &Value) -> Result<()> {
        if value["sequence"].as_u64() != Some(self.chunks) || self.chunks >= 512 {
            return Err("PDF chunk order/limit mismatch".into());
        }
        let encoded = value["data"]
            .as_str()
            .filter(|s| s.len() <= 90000)
            .ok_or("Invalid PDF chunk")?;
        let bytes = STANDARD
            .decode(encoded)
            .map_err(|_| "Invalid PDF encoding")?;
        if bytes.len() > 65536 || self.bytes + bytes.len() > LIMIT {
            return Err("PDF exceeds 16 MiB limit".into());
        }
        if self.chunks == 0 && !bytes.starts_with(b"%PDF-") {
            return Err("Missing PDF signature".into());
        }
        self.file
            .write_all(&bytes)
            .map_err(|_| "PDF write failed; partial output retained")?;
        self.hash.update(&bytes);
        self.bytes += bytes.len();
        self.chunks += 1;
        Ok(())
    }
    pub fn finish(&mut self, result: &Value, args: &Value) -> Result<Value> {
        if self.sealed {
            return Err("PDF output already sealed".into());
        }
        self.sealed = true;
        if let Some(e) = &self.failure {
            return Err(e.clone());
        }
        if result["pdf_stream_complete"] != true
            || result["bytes"].as_u64() != Some(self.bytes as u64)
            || result["chunks"].as_u64() != Some(self.chunks)
            || self.bytes < 5
        {
            return Err("PDF stream incomplete; partial output retained".into());
        }
        sync_output(&self.file, &self.parent, &self.path)?;
        Ok(
            json!({"saved":true,"output_pc":args["output_pc"],"output_path":args["output_path"],"native_path":self.path,"bytes":self.bytes,"sha256":format!("{:x}",self.hash.clone().finalize())}),
        )
    }
}

pub fn save_download(destination: &Destination, result: &Value, args: &Value) -> Result<Value> {
    let source = &result["download_save_source"];
    let raw = source["path"]
        .as_str()
        .filter(|s| s.len() <= 4096)
        .ok_or("Download source unavailable")?;
    let path = Path::new(raw);
    let size = source["size"]
        .as_u64()
        .filter(|size| *size <= 128 * 1024 * 1024)
        .ok_or("Download size exceeds 128 MiB")?;
    if !path.is_absolute()
        || path.components().any(|c| matches!(c, Component::ParentDir))
        || path.file_name().and_then(|s| s.to_str()) != source["basename"].as_str()
        || source["download_id"].as_u64().is_none()
    {
        return Err("Download source identity invalid".into());
    }
    // The extension supplies this private path only after rechecking an observed
    // complete download token. Never accept a caller-supplied source path.
    let parent = open_directory(path.parent().ok_or("Download parent unavailable")?)?;
    let name =
        CString::new(path.file_name().unwrap().as_bytes()).map_err(|_| "Invalid download name")?;
    let fd = unsafe {
        libc::openat(
            parent.as_raw_fd(),
            name.as_ptr(),
            libc::O_RDONLY | libc::O_NONBLOCK | libc::O_NOFOLLOW | libc::O_CLOEXEC,
        )
    };
    if fd < 0 {
        return Err("Completed download file unavailable".into());
    }
    let mut input = unsafe { File::from_raw_fd(fd) };
    let before = input
        .metadata()
        .map_err(|_| "Download metadata unavailable")?;
    if !before.is_file() || before.len() != size {
        return Err("Completed download size/type changed".into());
    }
    let mut output = destination.create_file()?;
    let mut hash = Sha256::new();
    let mut count = 0u64;
    let mut bytes = [0u8; 65536];
    loop {
        let n = input
            .read(&mut bytes)
            .map_err(|_| "Download read failed; partial output retained")?;
        if n == 0 {
            break;
        }
        count += n as u64;
        if count > size {
            return Err("Download changed while copying; partial output retained".into());
        }
        output
            .write_all(&bytes[..n])
            .map_err(|_| "Download save failed; partial output retained")?;
        hash.update(&bytes[..n]);
    }
    let after = input
        .metadata()
        .map_err(|_| "Download identity unavailable after copy")?;
    let named = fs::symlink_metadata(path).map_err(|_| "Download path changed during copy")?;
    if count != size
        || before.dev() != after.dev()
        || before.ino() != after.ino()
        || before.len() != after.len()
        || before.mtime() != after.mtime()
        || before.mtime_nsec() != after.mtime_nsec()
        || before.ctime() != after.ctime()
        || before.ctime_nsec() != after.ctime_nsec()
        || !named.is_file()
        || named.dev() != before.dev()
        || named.ino() != before.ino()
    {
        return Err("Download changed while copying; partial output retained".into());
    }
    sync_output(&output, &destination.parent, &destination.path)?;
    Ok(
        json!({"saved":true,"source_retained":true,"download_id":source["download_id"],"output_pc":args["output_pc"],"output_path":args["output_path"],"native_path":destination.path,"bytes":count,"sha256":format!("{:x}",hash.finalize())}),
    )
}

pub fn explicit_upload(args: &Value, config: &Value) -> Result<Value> {
    let pc = args["source_pc"].as_str().ok_or("source_pc required")?;
    let paths = args["paths"]
        .as_array()
        .filter(|a| !a.is_empty() && a.len() <= 16)
        .ok_or("Select 1-16 files")?;
    let mut entries = Vec::new();
    let mut total = 0u64;
    for path in paths {
        let raw = path.as_str().ok_or("Upload path required")?;
        let path = pc_path(pc, raw, config)?;
        let parent = open_directory(path.parent().ok_or("Upload parent unavailable")?)?;
        let name = CString::new(
            path.file_name()
                .ok_or("Upload filename required")?
                .as_bytes(),
        )
        .map_err(|_| "Invalid upload filename")?;
        let fd = unsafe {
            libc::openat(
                parent.as_raw_fd(),
                name.as_ptr(),
                libc::O_RDONLY | libc::O_NOFOLLOW | libc::O_NONBLOCK | libc::O_CLOEXEC,
            )
        };
        if fd < 0 {
            return Err("Upload source unavailable on the named PC".into());
        }
        let mut file = unsafe { File::from_raw_fd(fd) };
        let meta = file.metadata().map_err(|_| "Upload metadata unavailable")?;
        let rechecked = pc_path(pc, raw, config)?;
        let named = fs::symlink_metadata(&rechecked).map_err(|_| "Upload source changed")?;
        if path != rechecked
            || !named.is_file()
            || meta.dev() != named.dev()
            || meta.ino() != named.ino()
        {
            return Err("Upload source changed during PC resolution".into());
        }
        total = total
            .checked_add(meta.len())
            .ok_or("Upload size overflow")?;
        if !meta.is_file() || total > 128 * 1024 * 1024 {
            return Err("Select regular files totaling at most 128 MiB".into());
        }
        let mut hash = Sha256::new();
        let mut count = 0u64;
        let mut buf = [0u8; 65536];
        loop {
            let n = file.read(&mut buf).map_err(|_| "Upload read failed")?;
            if n == 0 {
                break;
            }
            count += n as u64;
            if count > meta.len() {
                return Err("Upload source changed".into());
            }
            hash.update(&buf[..n]);
        }
        if count != meta.len() {
            return Err("Upload source changed".into());
        }
        entries.push(json!({"path":path,"size":count,"sha256":format!("{:x}",hash.finalize())}));
    }
    let mut out = args.clone();
    out["local_files"] = json!(entries);
    out["native_exact_paths"] = json!(true);
    Ok(out)
}

#[cfg(test)]
mod tests {
    use super::*;
    fn temp() -> tempfile::TempDir {
        let root = Path::new(env!("CARGO_MANIFEST_DIR")).join(".tmp/browser-files-tests");
        fs::create_dir_all(&root).unwrap();
        tempfile::tempdir_in(root).unwrap()
    }
    #[test]
    fn routes_only_explicit_pc_and_confines_container_paths() {
        let dir = temp();
        let meta = fs::metadata(dir.path()).unwrap();
        let config = json!({"dc_box_mounts":[{"source":dir.path(),"destination":"/home/a","device":meta.dev(),"inode":meta.ino()}]});
        assert_eq!(
            pc_path("main", "/home/a/a.pdf", &config).unwrap(),
            Path::new("/home/a/a.pdf")
        );
        assert_eq!(
            pc_path("dc-box", "/home/a/a.pdf", &config).unwrap(),
            dir.path().join("a.pdf")
        );
        assert!(pc_path("dc-box", "/etc/a.pdf", &config).is_err());
        assert!(pc_path("dc-box", "/home/a/../a.pdf", &config).is_err());
        std::os::unix::fs::symlink("/", dir.path().join("escape")).unwrap();
        assert!(pc_path("dc-box", "/home/a/escape/a.pdf", &config).is_err());
    }
    #[test]
    fn pdf_is_ordered_bounded_no_overwrite_and_keeps_partial_output() {
        let dir = temp();
        let path = dir.path().join("result.pdf");
        let args = json!({"output_pc":"main","output_path":path});
        let mut output = PdfOutput::create(&destination(&args, &json!({})).unwrap()).unwrap();
        output.chunk(&json!({"sequence":0,"data":STANDARD.encode(b"%PDF-fixture")}));
        let result = output
            .finish(
                &json!({"pdf_stream_complete":true,"bytes":12,"chunks":1}),
                &args,
            )
            .unwrap();
        assert_eq!(result["bytes"], 12);
        assert!(destination(&args, &json!({})).is_err());
        assert!(destination(&args, &json!({})).is_err());
        output.chunk(&json!({"sequence":9,"data":""}));
        assert!(
            output
                .finish(
                    &json!({"pdf_stream_complete":true,"bytes":12,"chunks":1}),
                    &args
                )
                .is_err()
        );
        assert_eq!(fs::read(path).unwrap(), b"%PDF-fixture");
    }
    #[test]
    fn longest_mount_prefix_and_identity_guard_match_nested_binds() {
        let home = temp();
        let nested = temp();
        let downloads = temp();
        let mount = |path: &Path, dest: &str| {
            let m = fs::metadata(path).unwrap();
            json!({"source":path,"destination":dest,"device":m.dev(),"inode":m.ino()})
        };
        let config = json!({"dc_box_mounts":[mount(home.path(),"/home/a"),mount(nested.path(),"/home/a/.cache"),mount(downloads.path(),"/mnt/downloads"),{"destination":"/home/a/.bashrc","blocked":true}]});
        assert_eq!(
            pc_path("dc-box", "/home/a/.cache/a.pdf", &config).unwrap(),
            nested.path().join("a.pdf")
        );
        assert_eq!(
            pc_path("dc-box", "/mnt/downloads/a.pdf", &config).unwrap(),
            downloads.path().join("a.pdf")
        );
        assert!(pc_path("dc-box", "/home/a/.bashrc", &config).is_err());
        let mut changed = config;
        changed["dc_box_mounts"][0]["inode"] = json!(0);
        assert!(pc_path("dc-box", "/home/a/a.pdf", &changed).is_err());
    }
    #[test]
    fn explicit_upload_uses_only_selected_pc_and_checks_regular_bytes() {
        let home = temp();
        let m = fs::metadata(home.path()).unwrap();
        fs::write(home.path().join("input.txt"), b"fixture").unwrap();
        let config = json!({"dc_box_mounts":[{"source":home.path(),"destination":"/home/a","device":m.dev(),"inode":m.ino()}]});
        let result = explicit_upload(
            &json!({"source_pc":"dc-box","paths":["/home/a/input.txt"]}),
            &config,
        )
        .unwrap();
        assert_eq!(
            result["local_files"][0]["path"],
            home.path().join("input.txt").to_string_lossy().as_ref()
        );
        assert_eq!(result["local_files"][0]["size"], 7);
        assert!(
            explicit_upload(&json!({"source_pc":"dc-box","paths":["/home/a"]}), &config).is_err()
        );
    }
    #[test]
    fn malformed_or_oversize_pdf_chunks_never_write_unbounded_data() {
        let home = temp();
        let path = home.path().join("bad.pdf");
        let mut output = PdfOutput::create(
            &destination(&json!({"output_pc":"main","output_path":path}), &json!({})).unwrap(),
        )
        .unwrap();
        output.chunk(&json!({"sequence":1,"data":STANDARD.encode(b"%PDF-fixture")}));
        assert!(
            output
                .finish(
                    &json!({"pdf_stream_complete":true,"bytes":0,"chunks":0}),
                    &json!({})
                )
                .is_err()
        );
        assert_eq!(fs::metadata(path).unwrap().len(), 0);
        let path = home.path().join("large.pdf");
        let mut output = PdfOutput::create(
            &destination(&json!({"output_pc":"main","output_path":path}), &json!({})).unwrap(),
        )
        .unwrap();
        output.chunk(&json!({"sequence":0,"data":"A".repeat(90001)}));
        assert!(output.finish(&json!({}), &json!({})).is_err());
        assert_eq!(fs::metadata(path).unwrap().len(), 0);
    }
    #[test]
    fn held_output_directory_prevents_symlink_redirection_and_reports_renames() {
        let root = temp();
        let original = root.path().join("original");
        let moved = root.path().join("moved");
        let trap = root.path().join("trap");
        fs::create_dir(&original).unwrap();
        fs::create_dir(&trap).unwrap();
        let args = json!({"output_pc":"main","output_path":original.join("out.pdf")});
        let dest = destination(&args, &json!({})).unwrap();
        fs::rename(&original, &moved).unwrap();
        std::os::unix::fs::symlink(&trap, &original).unwrap();
        let mut output = PdfOutput::create(&dest).unwrap();
        output.chunk(&json!({"sequence":0,"data":STANDARD.encode(b"%PDF-fixture")}));
        assert!(
            output
                .finish(
                    &json!({"pdf_stream_complete":true,"bytes":12,"chunks":1}),
                    &args
                )
                .is_err()
        );
        assert!(!trap.join("out.pdf").exists());
        assert_eq!(fs::read(moved.join("out.pdf")).unwrap(), b"%PDF-fixture");
    }
}
