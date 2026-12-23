//! Control's bundled and app-owned skills.
//! Frontmatter and file-window behavior adapted from codex-free (LICENSE.codex-free).

use serde::Serialize;
use serde_json::{Value, json};
use std::collections::HashSet;
use std::ffi::{CStr, CString};
use std::fs::{self, File, OpenOptions};
use std::io::{self, Read, Write};
use std::os::fd::{AsRawFd, FromRawFd};
use std::os::unix::fs::{MetadataExt, OpenOptionsExt};
use std::path::Path;

const SKILL_FILE: &str = "SKILL.md";
const LOCAL_APPS: &str = "local-apps";
const LOCAL_APPS_DISABLED: &str = ".local-apps-disabled";

struct Builtin {
    name: &'static str,
    description: &'static str,
    content: &'static str,
}

impl Builtin {
    fn path(&self) -> String {
        format!("builtin:{}/SKILL.md", self.name)
    }
}

const BUILTINS: &[Builtin] = &[
    Builtin {
        name: "create-skills",
        description: "Create, edit, and check Control skills using the Android file tools.",
        content: include_str!("create_skills.md"),
    },
    Builtin {
        name: LOCAL_APPS,
        description: "Create and edit local apps with Android file and exec tools. Open them from Home → Apps, immediately left of Browser.",
        content: include_str!("local_apps_skill.md"),
    },
];
const FLOATING_WINDOWS: &str = include_str!("floating_windows_skill.md");
const UI_TESTING: &str = include_str!("ui_testing_skill.md");
const SEED_MARKER: &str = ".control-skills-initialized";
const INITIALIZATION_NOTICE: &str = "Android skill storage has not finished initializing.";
const MAX_NAME_BYTES: usize = 64;
const MAX_HEADER_BYTES: usize = 16 * 1024;
const MAX_FILE_BYTES: usize = 8 * 1024 * 1024;
const MAX_PAGE_LINES: usize = 1000;
const MAX_PAGE_BYTES: usize = 128 * 1024;
const MAX_ENTRIES: usize = 1024;
const MAX_RESOURCE_DEPTH: usize = 16;
const MAX_RESOURCES: usize = 50;
const MAX_RESOURCE_BYTES: usize = 16 * 1024;

#[derive(Debug)]
pub(crate) struct SkillReply {
    pub text: String,
    pub structured: Option<Value>,
}

#[derive(Serialize)]
struct Skill {
    name: String,
    description: String,
    scope: &'static str,
    path: String,
    #[serde(skip)]
    folder: Option<String>,
}

struct Catalog {
    skills: Vec<Skill>,
    root: Option<File>,
    limited: bool,
    unavailable: bool,
    unreadable: bool,
}

fn app_dir(path: &Path) -> io::Result<File> {
    if !path.is_absolute() {
        return Err(io::ErrorKind::InvalidInput.into());
    }
    OpenOptions::new()
        .read(true)
        .custom_flags(libc::O_DIRECTORY | libc::O_NOFOLLOW | libc::O_CLOEXEC)
        .open(path)
}

fn open_at(dir: &File, name: &str, flags: libc::c_int) -> io::Result<File> {
    if !valid_component(name) {
        return Err(io::ErrorKind::InvalidInput.into());
    }
    let name = CString::new(name).map_err(|_| io::ErrorKind::InvalidInput)?;
    // All callers pass one relative component to a descriptor owned by this process.
    let fd = unsafe {
        libc::openat(
            dir.as_raw_fd(),
            name.as_ptr(),
            flags | libc::O_CLOEXEC | libc::O_NOFOLLOW,
            0o600 as libc::mode_t,
        )
    };
    if fd < 0 {
        return Err(io::Error::last_os_error());
    }
    // openat returned a new descriptor, with ownership transferred to File.
    Ok(unsafe { File::from_raw_fd(fd) })
}

fn open_dir(dir: &File, name: &str) -> io::Result<File> {
    open_at(dir, name, libc::O_RDONLY | libc::O_DIRECTORY)
}

fn open_regular(dir: &File, name: &str) -> io::Result<File> {
    // O_NONBLOCK keeps a replaced FIFO from blocking the bridge before fstat.
    let file = open_at(dir, name, libc::O_RDONLY | libc::O_NONBLOCK)?;
    let metadata = file.metadata()?;
    if !metadata.is_file() || metadata.nlink() != 1 {
        return Err(io::ErrorKind::InvalidData.into());
    }
    Ok(file)
}

fn ensure_dir(dir: &File, name: &CStr) -> io::Result<File> {
    // The name is one fixed, relative directory component.
    if unsafe { libc::mkdirat(dir.as_raw_fd(), name.as_ptr(), 0o700) } != 0 {
        let error = io::Error::last_os_error();
        if error.kind() != io::ErrorKind::AlreadyExists {
            return Err(error);
        }
    }
    open_dir(dir, name.to_str().map_err(|_| io::ErrorKind::InvalidInput)?)
}

fn publish_example(files: &File, example: &File, content: &str) -> io::Result<()> {
    let mut random = [0u8; 8];
    getrandom::fill(&mut random).map_err(|_| io::Error::other("seed name unavailable"))?;
    let temp_name = format!(".control-skill-seed-{:016x}", u64::from_ne_bytes(random));
    let temp = CString::new(temp_name.as_str()).map_err(|_| io::ErrorKind::InvalidInput)?;
    let create = libc::O_WRONLY | libc::O_CREAT | libc::O_EXCL;
    let mut seed = open_at(files, &temp_name, create)?;
    let published = (|| {
        seed.write_all(content.as_bytes())?;
        seed.sync_all()?;

        // As in files/backend.rs, publish in one step without replacing an existing file.
        const RENAME_NOREPLACE: libc::c_uint = 1;
        let result = unsafe {
            libc::syscall(
                libc::SYS_renameat2,
                files.as_raw_fd(),
                temp.as_ptr(),
                example.as_raw_fd(),
                c"SKILL.md".as_ptr(),
                RENAME_NOREPLACE,
            )
        };
        if result == 0 {
            return Ok(true);
        }
        let error = io::Error::last_os_error();
        if error.kind() == io::ErrorKind::AlreadyExists {
            return Ok(false);
        }
        Err(error)
    })();
    if matches!(published, Ok(true)) {
        return Ok(());
    }

    // The staged file still belongs to this call when the rename did not succeed.
    let cleanup = unsafe { libc::unlinkat(files.as_raw_fd(), temp.as_ptr(), 0) };
    published?;
    if cleanup != 0 {
        return Err(io::Error::last_os_error());
    }
    Ok(())
}

/// Initialize the editable examples before exposing the app bridge's tools.
pub(crate) fn provision(files_dir: &Path) -> io::Result<()> {
    let files = app_dir(files_dir)?;
    match open_regular(&files, SEED_MARKER) {
        Ok(marker) => {
            marker.sync_all()?;
            return files.sync_all();
        }
        Err(error) if error.kind() == io::ErrorKind::NotFound => {}
        Err(error) => return Err(error),
    }
    let skills = ensure_dir(&files, c"skills")?;
    for (name, content) in [
        (c"ui-testing", UI_TESTING),
        (c"floating-windows", FLOATING_WINDOWS),
    ] {
        let example = ensure_dir(&skills, name)?;
        publish_example(&files, &example, content)?;
        example.sync_all()?;
    }

    // Files from an unfinished initialization are preserved on retry. Commit the
    // marker only after publication and directory metadata are durable.
    skills.sync_all()?;
    files.sync_all()?;
    let create = libc::O_WRONLY | libc::O_CREAT | libc::O_EXCL;
    let marker = match open_at(&files, SEED_MARKER, create) {
        Ok(marker) => marker,
        Err(error) if error.kind() == io::ErrorKind::AlreadyExists => {
            open_regular(&files, SEED_MARKER)?
        }
        Err(error) => return Err(error),
    };
    marker.sync_all()?;
    files.sync_all()
}

fn valid_component(name: &str) -> bool {
    !name.is_empty()
        && name != "."
        && name != ".."
        && !name.contains(['/', '\\'])
        && !name.chars().any(char::is_control)
}

fn sorted_entries(dir: &File, remaining: &mut usize) -> io::Result<(Vec<String>, bool)> {
    // /proc/self/fd identifies the open directory, even after a path rename.
    let mut names = Vec::new();
    let entries = fs::read_dir(format!("/proc/self/fd/{}", dir.as_raw_fd()))?;
    let mut limited = false;
    for entry in entries {
        if *remaining == 0 {
            limited = true;
            break;
        }
        *remaining -= 1;
        if let Ok(name) = entry?.file_name().into_string() {
            if valid_component(&name) {
                names.push(name);
            }
        }
    }
    names.sort();
    Ok((names, limited))
}

/// A wrapped YAML scalar should stay on one line in the catalogue.
fn single_line(raw: Option<&serde_yaml::Value>) -> String {
    match raw.and_then(serde_yaml::Value::as_str) {
        Some(s) => s.split_whitespace().collect::<Vec<_>>().join(" "),
        None => String::new(),
    }
}

fn parse_frontmatter(contents: &str, default_name: &str) -> Option<(String, String)> {
    let text = contents.strip_prefix('\u{feff}').unwrap_or(contents);
    let mut lines = text.split('\n').map(|line| line.trim_end_matches('\r'));
    if lines.next().map(str::trim) != Some("---") {
        return None;
    }
    let mut block = String::new();
    for line in lines {
        if line.trim() != "---" {
            block.push_str(line);
            block.push('\n');
            continue;
        }
        block.pop();
        let parsed: serde_yaml::Value = serde_yaml::from_str(&block).ok()?;
        let mapping = parsed.as_mapping()?;
        let get = |key: &str| mapping.get(serde_yaml::Value::String(key.to_string()));
        let mut name = single_line(get("name"));
        if name.is_empty() {
            name = default_name.to_string();
        }
        let description = single_line(get("description"));
        return (name.len() <= MAX_NAME_BYTES && !description.is_empty())
            .then_some((name, description));
    }
    None
}

fn local_apps_enabled(files_dir: Option<&Path>) -> bool {
    files_dir.is_none_or(|dir| {
        matches!(fs::symlink_metadata(dir.join(LOCAL_APPS_DISABLED)),
            Err(error) if error.kind() == io::ErrorKind::NotFound)
    })
}

fn catalog(files_dir: Option<&Path>, apps_enabled: bool) -> Catalog {
    let mut catalog = Catalog {
        skills: BUILTINS
            .iter()
            .filter(|guide| apps_enabled || guide.name != LOCAL_APPS)
            .map(|guide| Skill {
                name: guide.name.into(),
                description: guide.description.into(),
                scope: "builtin",
                path: guide.path(),
                folder: None,
            })
            .collect(),
        root: None,
        limited: false,
        unavailable: files_dir.is_none(),
        unreadable: false,
    };
    let Some(files_dir) = files_dir else {
        return catalog;
    };
    let root = match app_dir(files_dir).and_then(|dir| open_dir(&dir, "skills")) {
        Ok(root) => root,
        Err(error) => {
            catalog.unavailable = error.kind() != io::ErrorKind::NotFound;
            return catalog;
        }
    };
    let mut remaining = MAX_ENTRIES;
    let Ok((folders, limited)) = sorted_entries(&root, &mut remaining) else {
        catalog.unavailable = true;
        return catalog;
    };
    catalog.limited = limited;
    let mut seen: HashSet<_> = BUILTINS.iter().map(|guide| guide.name.to_owned()).collect();
    for folder in folders {
        if BUILTINS
            .iter()
            .any(|guide| folder.eq_ignore_ascii_case(guide.name))
        {
            continue;
        }
        let header = open_dir(&root, &folder)
            .and_then(|dir| open_regular(&dir, SKILL_FILE))
            .and_then(|file| {
                let mut bytes = Vec::new();
                file.take((MAX_HEADER_BYTES + 1) as u64)
                    .read_to_end(&mut bytes)?;
                if bytes.len() > MAX_HEADER_BYTES {
                    let end = bytes[..MAX_HEADER_BYTES]
                        .iter()
                        .rposition(|&byte| byte == b'\n')
                        .map_or(0, |index| index + 1);
                    bytes.truncate(end);
                }
                Ok(bytes)
            });
        let header = match header {
            Ok(header) => header,
            Err(error) => {
                catalog.unreadable |= error.kind() == io::ErrorKind::PermissionDenied;
                continue;
            }
        };
        // Body bytes outside the bounded YAML header do not participate in discovery.
        let prefix = std::str::from_utf8(&header).unwrap_or_else(|error| {
            std::str::from_utf8(&header[..error.valid_up_to()]).unwrap_or("")
        });
        let Some((name, description)) = parse_frontmatter(prefix, &folder) else {
            continue;
        };
        if !seen.insert(name.to_lowercase()) {
            continue;
        }
        let path = files_dir.join("skills").join(&folder).join(SKILL_FILE);
        catalog.skills.push(Skill {
            name,
            description,
            scope: "user",
            path: path.to_string_lossy().into_owned(),
            folder: Some(folder),
        });
    }
    catalog
        .skills
        .sort_by(|left, right| left.name.cmp(&right.name));
    catalog.root = Some(root);
    catalog
}

fn list(catalog: Catalog, files_dir: Option<&Path>, initialization_failed: bool) -> SkillReply {
    let mut skills = Vec::new();
    let mut details = String::new();
    let mut truncated = catalog.limited;
    for skill in catalog.skills {
        let row = format!(
            "- {} ({}) — {}\n  {}\n",
            skill.name, skill.scope, skill.description, skill.path
        );
        if skill.folder.is_some() && details.len() + row.len() > MAX_PAGE_BYTES - 1024 {
            truncated = true;
            continue;
        }
        details.push_str(&row);
        skills.push(skill);
    }
    let count = skills.len();
    let suffix = if count == 1 { "" } else { "s" };
    let mut text = format!(
        "{count} skill{suffix} available. Read one with skills(name=...) before using it.\n\n{details}"
    );
    if let Some(files_dir) = files_dir {
        text.push_str(&format!(
            "\nUser skills: {}\n",
            files_dir.join("skills").display()
        ));
        if local_apps_enabled(Some(files_dir)) {
            text.push_str(&format!(
                "Personal Apps repository selection: {} (Java Properties; checkout is the editable Termux path). Configure it in Settings → Apps repository.\n",
                files_dir.join("apps-repository.properties").display()
            ));
        }
    }
    if initialization_failed {
        text.push_str(&format!("\n{INITIALIZATION_NOTICE}\n"));
    } else if catalog.unavailable {
        text.push_str("\nAndroid skill storage is unavailable.\n");
    }
    if catalog.unreadable {
        text.push_str("\nControl could not read some SKILL.md files under its Android app UID.\n");
    }
    if truncated {
        text.push_str("\nThe catalogue reached its scan or output limit.\n");
    }
    let text = text.trim_end().to_string();
    SkillReply {
        structured: Some(json!({ "skills": skills, "content": text })),
        text,
    }
}

fn resolve_resource(resource: &str) -> Result<String, String> {
    let relative = resource.replace('\\', "/");
    let relative = relative.strip_prefix("./").unwrap_or(&relative);
    let is_drive =
        resource.as_bytes().get(1) == Some(&b':') && resource.as_bytes()[0].is_ascii_alphabetic();
    if is_drive
        || relative.len() > 4096
        || relative.split('/').count() > MAX_RESOURCE_DEPTH
        || relative.split('/').any(|part| !valid_component(part))
    {
        return Err("Resource must be a path inside the skill.".into());
    }
    Ok(relative.into())
}

fn read_resource(dir: &File, name: &str) -> io::Result<String> {
    let (parent, file) = name.rsplit_once('/').unwrap_or(("", name));
    let mut dir = dir.try_clone()?;
    for part in parent.split('/').filter(|part| !part.is_empty()) {
        dir = open_dir(&dir, part)?;
    }
    let file = open_regular(&dir, file)?;
    let mut bytes = Vec::new();
    file.take((MAX_FILE_BYTES + 1) as u64)
        .read_to_end(&mut bytes)?;
    if bytes.len() > MAX_FILE_BYTES {
        return Err(io::Error::new(
            io::ErrorKind::InvalidData,
            "file is too large",
        ));
    }
    String::from_utf8(bytes).map_err(|_| io::ErrorKind::InvalidData.into())
}

fn package_files(dir: &File) -> Vec<String> {
    fn walk(
        dir: &File,
        prefix: &str,
        depth: usize,
        remaining: &mut usize,
        bytes: &mut usize,
        found: &mut Vec<String>,
    ) {
        let Ok((names, _)) = sorted_entries(dir, remaining) else {
            return;
        };
        for name in names {
            if found.len() >= MAX_RESOURCES {
                return;
            }
            let relative = format!("{prefix}{name}");
            if let Ok(child) = open_dir(dir, &name) {
                if depth < MAX_RESOURCE_DEPTH {
                    walk(
                        &child,
                        &(relative + "/"),
                        depth + 1,
                        remaining,
                        bytes,
                        found,
                    );
                }
            } else if relative != SKILL_FILE
                && relative.len() <= 4096
                && relative.len() <= *bytes
                && open_regular(dir, &name).is_ok()
            {
                *bytes -= relative.len();
                found.push(relative);
            }
        }
    }
    let mut found = Vec::new();
    let mut remaining = MAX_ENTRIES;
    let mut bytes = MAX_RESOURCE_BYTES;
    walk(dir, "", 1, &mut remaining, &mut bytes, &mut found);
    found
}

/// Render a line page with the reference tool's exact offset and cutoff rules.
fn file_window(
    contents: &str,
    offset: usize,
    requested: Option<usize>,
) -> (String, Option<String>) {
    let total = contents.split('\n').count();
    let start = offset.min(total);
    let limit = requested.unwrap_or(MAX_PAGE_LINES).min(MAX_PAGE_LINES);
    let mut kept = Vec::new();
    let mut bytes = 0usize;
    let mut cut_on_bytes = false;
    for line in contents.split('\n').skip(start).take(limit) {
        let size = line.len() + 1;
        if bytes + size > MAX_PAGE_BYTES {
            if kept.is_empty() {
                let limit = line.len().min(MAX_PAGE_BYTES);
                kept.push(String::from_utf8_lossy(&line.as_bytes()[..limit]).into_owned());
            }
            cut_on_bytes = true;
            break;
        }
        kept.push(line.to_string());
        bytes += size;
    }
    let end = start + kept.len();
    let notice = if start == 0 && end == total && !cut_on_bytes {
        None
    } else {
        let reason = if cut_on_bytes {
            ", cut at the byte budget"
        } else {
            ""
        };
        let more = if end < total {
            format!(" — call again with offset={end} for the rest")
        } else {
            String::new()
        };
        Some(format!(
            "(showing lines {}-{} of {}{}{})",
            start + 1,
            end,
            total,
            reason,
            more
        ))
    };
    (kept.join("\n"), notice)
}

fn uint_arg(args: &Value, key: &str) -> Option<usize> {
    let value = args.get(key)?;
    let number = value.as_u64().or_else(|| {
        value
            .as_f64()
            .filter(|value| value.is_finite() && *value >= 0.0 && value.fract() == 0.0)
            .map(|value| value as u64)
    })?;
    Some(usize::try_from(number).unwrap_or(usize::MAX))
}

pub(crate) fn call(files_dir: Option<&Path>, args: &Value) -> Result<SkillReply, String> {
    call_inner(files_dir, false, args)
}

pub(crate) fn call_uninitialized(files_dir: &Path, args: &Value) -> Result<SkillReply, String> {
    call_inner(Some(files_dir), true, args)
}

fn call_inner(
    files_dir: Option<&Path>,
    initialization_failed: bool,
    args: &Value,
) -> Result<SkillReply, String> {
    if args.is_null() || args.as_object().is_some_and(|args| args.is_empty()) {
        let disk_root = if initialization_failed {
            None
        } else {
            files_dir
        };
        return Ok(list(
            catalog(disk_root, local_apps_enabled(files_dir)),
            files_dir,
            initialization_failed,
        ));
    }
    let fields = args
        .as_object()
        .ok_or("Expected a skills argument object.")?;
    if !fields.contains_key("name") {
        return Err("name is required when reading a resource or specifying a page.".into());
    }
    if fields
        .keys()
        .any(|key| !matches!(key.as_str(), "name" | "resource" | "offset" | "limit"))
    {
        return Err("Unsupported skills argument.".into());
    }
    let name = args["name"].as_str().unwrap_or("").trim();
    if name.is_empty() {
        return Err("A skill name is required.".into());
    }
    if name.len() > MAX_NAME_BYTES {
        return Err("Skill names can be at most 64 UTF-8 bytes.".into());
    }
    let resource = args["resource"].as_str().unwrap_or("").trim();
    let resource = resolve_resource(if resource.is_empty() {
        SKILL_FILE
    } else {
        resource
    })?;
    let offset = uint_arg(args, "offset").unwrap_or(0);
    let limit = uint_arg(args, "limit");

    let wanted = name.to_lowercase();

    let (name, path, content, files) =
        if let Some(guide) = BUILTINS.iter().find(|guide| guide.name == wanted) {
            if guide.name == LOCAL_APPS && !local_apps_enabled(files_dir) {
                return Err("Local apps are disabled.".into());
            }
            if resource != SKILL_FILE {
                return Err(format!("{} has no file at {resource}.", guide.name));
            }
            let content = files_dir.map_or_else(
                || guide.content.to_string(),
                |path| {
                    guide
                        .content
                        .replace("<APP_FILES_DIR>", &path.to_string_lossy())
                },
            );
            (guide.name.to_string(), guide.path(), content, None)
        } else {
            if initialization_failed {
                return Err(INITIALIZATION_NOTICE.into());
            }
            let catalog = catalog(files_dir, local_apps_enabled(files_dir));
            let skill = catalog
                .skills
                .iter()
                .find(|skill| skill.name.to_lowercase() == wanted);
            let (Some(skill), Some(root)) = (skill, catalog.root) else {
                return Err(if catalog.unavailable {
                    "Android skill storage is unavailable.".into()
                } else {
                    format!("No skill named {name}. Use skills() to list available skills.")
                });
            };
            let Some(folder) = skill.folder.as_deref() else {
                return Err(format!("No skill named {name}."));
            };
            let dir = open_dir(&root, folder).map_err(|_| format!("No skill named {name}."))?;
            let content = read_resource(&dir, &resource).map_err(|_| {
                format!(
                    "{} has no readable UTF-8 file at {resource} (limit 8 MiB).",
                    skill.name
                )
            })?;
            let path = Path::new(&skill.path).with_file_name(&resource);
            (
                skill.name.clone(),
                path.to_string_lossy().into_owned(),
                content,
                Some(dir),
            )
        };
    let (body, notice) = file_window(&content, offset, limit);
    let mut text = format!("{name} — {path}\n\n{body}");
    if let Some(notice) = notice {
        text.push_str(&format!("\n{notice}"));
    } else if resource == SKILL_FILE {
        if let Some(dir) = files {
            let other_files = package_files(&dir);
            if !other_files.is_empty() {
                text.push_str(&format!(
                    "\nOther files in this skill, readable with resource=<path>: {}",
                    other_files.join(", ")
                ));
            }
        }
    }
    Ok(SkillReply {
        text,
        structured: None,
    })
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::os::unix::fs::{PermissionsExt, symlink};
    use std::path::PathBuf;
    use std::sync::atomic::{AtomicUsize, Ordering};

    static NEXT_TEMP: AtomicUsize = AtomicUsize::new(0);

    struct Fixture(PathBuf);

    impl Fixture {
        fn new() -> Self {
            loop {
                let id = NEXT_TEMP.fetch_add(1, Ordering::Relaxed);
                let path = std::env::temp_dir()
                    .join(format!("control-skills-{}-{id}", std::process::id()));
                match fs::create_dir(&path) {
                    Ok(()) => return Self(path),
                    Err(error) if error.kind() == io::ErrorKind::AlreadyExists => {}
                    Err(error) => panic!("create test directory: {error}"),
                }
            }
        }

        fn skill(&self, folder: &str, markdown: &str) -> PathBuf {
            let dir = self.0.join("skills").join(folder);
            fs::create_dir_all(&dir).unwrap();
            fs::write(dir.join(SKILL_FILE), markdown).unwrap();
            dir
        }

        fn call(&self, args: Value) -> SkillReply {
            call(Some(&self.0), &args).unwrap()
        }
    }

    impl Drop for Fixture {
        fn drop(&mut self) {
            let _ = fs::remove_dir_all(&self.0);
        }
    }

    #[test]
    fn builtin_is_available_without_storage_and_cannot_be_shadowed() {
        let offline = call(None, &json!({})).unwrap();
        assert_eq!(
            offline.structured.as_ref().unwrap()["skills"][0]["name"],
            "create-skills"
        );
        let guide = call(None, &json!({"name":"CREATE-SKILLS"})).unwrap();
        assert!(guide.text.contains("<APP_FILES_DIR>"));
        assert!(guide.structured.is_none());

        let fixture = Fixture::new();
        fixture.skill(
            "from-disk",
            "---\nname: Create-Skills\ndescription: Shadow\n---\n",
        );
        fixture.skill(
            "create-skills",
            "---\nname: other\ndescription: Shadow\n---\n",
        );
        let list = fixture.call(json!({}));
        let structured = list.structured.unwrap();
        assert_eq!(structured["skills"].as_array().unwrap().len(), 2);
        assert_eq!(structured["content"], list.text);
        let guide = fixture.call(json!({"name":"create-skills"}));
        assert!(guide.text.contains(&*fixture.0.to_string_lossy()));
        assert!(!guide.text.contains("Shadow"));
        assert!(!guide.text.contains("<APP_FILES_DIR>/skills"));
    }

    #[test]
    fn initialized_install_discovers_local_apps_and_reads_its_resolved_path() {
        let fixture = Fixture::new();
        fs::write(fixture.0.join(SEED_MARKER), "").unwrap();
        fixture.skill("local-apps", "---\nname: other\ndescription: Shadow\n---");
        fixture.skill("alias", "---\nname: Local-Apps\ndescription: Shadow\n---");
        provision(&fixture.0).unwrap();
        let list = fixture.call(json!({})).structured.unwrap();
        let skills = list["skills"].as_array().unwrap();
        assert_eq!(skills.len(), 2);
        assert_eq!(skills[1]["name"], "local-apps");
        assert_eq!(skills[1]["scope"], "builtin");
        let guide = fixture.call(json!({"name":"LOCAL-APPS"}));
        assert!(
            guide
                .text
                .contains(&format!("{}/apps/<slug>/", fixture.0.display()))
        );
        assert!(!guide.text.contains("<APP_FILES_DIR>"));
    }

    #[test]
    fn local_apps_toggle_applies_to_the_next_list_and_read() {
        let fixture = Fixture::new();
        provision(&fixture.0).unwrap();
        fixture.skill("alias", "---\nname: local-apps\ndescription: Shadow\n---");
        let disabled = fixture.0.join(LOCAL_APPS_DISABLED);
        let read = json!({"name":"LOCAL-APPS"});
        for enabled in [true, false, true] {
            if !enabled {
                fs::write(&disabled, "").unwrap();
            } else if disabled.exists() {
                fs::remove_file(&disabled).unwrap();
            }
            for uninitialized in [false, true] {
                let request = |args: &Value| call_inner(Some(&fixture.0), uninitialized, args);
                let catalog = request(&json!({})).unwrap().structured.unwrap();
                let skills = catalog["skills"].as_array().unwrap();
                assert_eq!(skills.iter().any(|s| s["name"] == LOCAL_APPS), enabled);
                assert_eq!(request(&read).is_ok(), enabled);
                assert!(request(&json!({"name":"create-skills"})).is_ok());
                assert_eq!(
                    request(&json!({"name":"ui-testing"})).is_ok(),
                    !uninitialized
                );
            }
        }
    }

    #[test]
    fn personal_repository_selection_is_discoverable_without_creating_configuration() {
        let fixture = Fixture::new();
        let metadata = fixture.0.join("apps-repository.properties");
        let catalog = fixture.call(json!({}));
        assert!(catalog.text.contains(metadata.to_str().unwrap()));
        assert!(!metadata.exists());
        let guide = fixture.call(json!({"name":"local-apps"}));
        assert!(guide.text.contains("Settings → Apps repository"));
        assert!(guide.text.contains(metadata.to_str().unwrap()));
        fs::write(fixture.0.join(LOCAL_APPS_DISABLED), "").unwrap();
        assert!(!fixture.call(json!({})).text.contains(metadata.to_str().unwrap()));
    }

    #[test]
    fn host_without_android_storage_serves_the_default_local_apps_guide() {
        let guide = call(None, &json!({"name":"local-apps"})).unwrap();
        assert!(guide.text.contains("<APP_FILES_DIR>/apps/<slug>/"));
    }

    #[test]
    fn disk_list_and_read_do_not_provision_files() {
        let fixture = Fixture::new();
        let list = fixture.call(json!(null));
        assert!(list.text.contains("2 skills available"));
        assert!(call(Some(&fixture.0), &json!({"name":"ui-testing"})).is_err());
        assert!(!fixture.0.join("skills").exists());
        assert!(!fixture.0.join(SEED_MARKER).exists());
        assert!(call(Some(&fixture.0), &json!({"offset": 1})).is_err());
        assert!(call(Some(&fixture.0), &json!({"name": null})).is_err());
    }

    #[test]
    fn yaml_metadata_and_case_insensitive_duplicates_match_the_reference() {
        let fixture = Fixture::new();
        fixture.skill(
            "a",
            "\u{feff}---\r\nname: \"Demo Skill\"\r\ndescription: >-\r\n  A folded\r\n  description.\r\n---\r\n",
        );
        fixture.skill("b", "---\nname: demo skill\ndescription: Duplicate\n---");
        fixture.skill(
            "fallback",
            "---\nname: null\ndescription: Use the folder name.\n---",
        );
        fixture.skill("bad", "---\nname: bad\ndescription: false\n---");
        let list = fixture.call(json!({})).structured.unwrap();
        let skills = list["skills"].as_array().unwrap();
        assert_eq!(
            skills
                .iter()
                .map(|skill| skill["name"].as_str().unwrap())
                .collect::<Vec<_>>(),
            ["Demo Skill", "create-skills", "fallback", "local-apps"]
        );
        assert_eq!(skills[0]["description"], "A folded description.");
        assert_eq!(skills[0]["scope"], "user");
        assert!(
            fixture
                .call(json!({"name":"DEMO SKILL"}))
                .text
                .contains("A folded")
        );
    }

    #[test]
    fn resource_resolution_stays_under_the_open_skill_directory() {
        let fixture = Fixture::new();
        let dir = fixture.skill("demo", "---\nname: demo\ndescription: Demo.\n---\n");
        let outside = fixture.0.join("outside.txt");
        fs::write(&outside, "private fixture").unwrap();
        fs::create_dir(dir.join("references")).unwrap();
        fs::write(dir.join("references/info.md"), "resource example").unwrap();
        symlink(&outside, dir.join("leak.md")).unwrap();
        symlink(&fixture.0, dir.join("redirect")).unwrap();
        let hardlink = match fs::hard_link(&outside, dir.join("hardlink.md")) {
            Ok(()) => Some("hardlink.md"),
            // Android app domains may deny creation even for a file owned by the test UID.
            Err(error)
                if cfg!(target_os = "android")
                    && error.kind() == io::ErrorKind::PermissionDenied =>
            {
                None
            }
            Err(error) => panic!("create hard-link fixture: {error}"),
        };
        symlink(&dir, fixture.0.join("skills/link")).unwrap();

        let body = fixture.call(json!({"name":"demo"}));
        assert!(body.text.contains("resource=<path>: references/info.md"));
        assert!(!body.text.contains("leak.md"));
        assert!(!body.text.contains("hardlink.md"));
        assert!(!body.text.contains("redirect"));
        let resource = fixture.call(json!({"name":"demo", "resource":"./references\\info.md"}));
        assert!(resource.text.contains("resource example"));
        for resource in [
            "../outside.txt",
            "/outside.txt",
            "C:\\outside.txt",
            "leak.md",
            "redirect/outside.txt",
        ]
        .into_iter()
        .chain(hardlink)
        {
            assert!(
                call(
                    Some(&fixture.0),
                    &json!({"name":"demo", "resource":resource})
                )
                .is_err()
            );
        }
    }

    #[test]
    fn skill_pages_return_reference_offsets_and_no_package_file_list() {
        let fixture = Fixture::new();
        let dir = fixture.skill(
            "demo",
            "---\nname: demo\ndescription: Demo.\n---\nHello\nWorld\n",
        );
        fs::write(dir.join("guide.md"), "a\nb\nc\n").unwrap();
        let page = fixture.call(json!({"name":"demo", "offset":4, "limit": 1.0}));
        assert!(page.text.contains("\n\nHello\n(showing lines 5-5 of 7"));
        assert!(page.text.contains("offset=5"));
        assert!(!page.text.contains("guide.md"));
        let long_line = "x".repeat(MAX_PAGE_BYTES - 1) + "é\nNext";
        let (page, notice) = file_window(&long_line, 0, None);
        assert!(page.ends_with('\u{fffd}'));
        let notice = notice.unwrap();
        assert!(notice.contains("cut at the byte budget"));
        assert!(notice.contains("offset=1"));
    }

    #[test]
    fn example_is_seeded_once_and_remains_editable_and_deletable() {
        let fixture = Fixture::new();
        provision(&fixture.0).unwrap();
        let example = fixture.0.join("skills/ui-testing/SKILL.md");
        assert_eq!(fs::read_to_string(&example).unwrap(), UI_TESTING);
        let metadata = example.metadata().unwrap();
        assert_eq!(metadata.uid(), fixture.0.metadata().unwrap().uid());
        assert_eq!(metadata.mode() & 0o777, 0o600);
        assert!(
            fixture
                .call(json!({"name":"ui-testing"}))
                .text
                .contains("Android UI testing")
        );

        let edit = "---\nname: ui-testing\ndescription: Customized.\n---\nMy notes.";
        fs::write(&example, edit).unwrap();
        provision(&fixture.0).unwrap();
        assert_eq!(fs::read_to_string(&example).unwrap(), edit);
        fs::remove_file(&example).unwrap();
        provision(&fixture.0).unwrap();
        assert!(!example.exists());
        assert!(call(Some(&fixture.0), &json!({"name":"ui-testing"})).is_err());
        let floating = fixture.0.join("skills/floating-windows/SKILL.md");
        assert_eq!(fs::read_to_string(&floating).unwrap(), FLOATING_WINDOWS);
        assert!(
            fixture
                .call(json!({"name":"floating-windows"}))
                .text
                .contains("Use Android app windows without interrupting the phone")
        );
        fs::remove_file(&floating).unwrap();
        provision(&fixture.0).unwrap();
        assert!(!floating.exists());
        assert!(!fixture.0.join("skills/create-skills").exists());
    }

    #[test]
    fn list_reports_files_unreadable_under_the_running_uid() {
        let fixture = Fixture::new();
        let dir = fixture.skill("demo", "---\nname: demo\ndescription: Demo.\n---\n");
        let file = dir.join(SKILL_FILE);
        fs::set_permissions(&file, fs::Permissions::from_mode(0o000)).unwrap();
        let readable = File::open(&file).is_ok();
        let list = fixture.call(json!({}));
        // A root-hosted test runner can read mode 000 anyway. Android app UID cannot.
        assert_eq!(
            list.text
                .contains("Control could not read some SKILL.md files"),
            !readable
        );
        fs::set_permissions(&file, fs::Permissions::from_mode(0o600)).unwrap();
        assert!(fixture.call(json!({"name":"demo"})).text.contains("Demo."));
    }

    #[test]
    fn initialization_errors_are_visible_without_hiding_the_bundled_guide() {
        let fixture = Fixture::new();
        fixture.skill("demo", "---\nname: demo\ndescription: Demo.\n---\n");
        let list = call_uninitialized(&fixture.0, &json!({})).unwrap();
        assert!(list.text.contains(INITIALIZATION_NOTICE));
        assert_eq!(
            list.structured.unwrap()["skills"].as_array().unwrap().len(),
            2
        );
        let guide = call_uninitialized(&fixture.0, &json!({"name":"create-skills"})).unwrap();
        assert!(guide.text.contains(&*fixture.0.to_string_lossy()));
        assert_eq!(
            call_uninitialized(&fixture.0, &json!({"name":"demo"})).unwrap_err(),
            INITIALIZATION_NOTICE
        );
    }

    #[test]
    fn failed_provisioning_retries_after_a_restart() {
        let fixture = Fixture::new();
        let skills = fixture.0.join("skills");
        fs::create_dir(&skills).unwrap();
        let obstructed = skills.join("ui-testing");
        fs::write(&obstructed, "Pre-existing non-directory").unwrap();
        assert!(provision(&fixture.0).is_err());
        assert!(!fixture.0.join(SEED_MARKER).exists());
        assert_eq!(
            fs::read_to_string(&obstructed).unwrap(),
            "Pre-existing non-directory"
        );

        fs::remove_file(&obstructed).unwrap();
        provision(&fixture.0).unwrap();
        assert!(fixture.0.join(SEED_MARKER).is_file());
        assert_eq!(
            fs::read_to_string(obstructed.join(SKILL_FILE)).unwrap(),
            UI_TESTING
        );
    }

    #[test]
    fn uncommitted_publication_can_resume_without_replacement() {
        let fixture = Fixture::new();
        let skills = fixture.0.join("skills/ui-testing");
        fs::create_dir_all(&skills).unwrap();
        let interrupted = fixture.0.join(".control-skill-seed-interrupted");
        fs::write(&interrupted, "An earlier staged write").unwrap();

        provision(&fixture.0).unwrap();
        assert_eq!(
            fs::read_to_string(skills.join(SKILL_FILE)).unwrap(),
            UI_TESTING
        );
        assert_eq!(
            fs::read_to_string(&interrupted).unwrap(),
            "An earlier staged write"
        );
        assert_eq!(skills.join(SKILL_FILE).metadata().unwrap().nlink(), 1);
        assert!(fixture.0.join(SEED_MARKER).is_file());
    }

    #[test]
    fn provisioning_preserves_existing_examples_and_refuses_redirected_storage() {
        let fixture = Fixture::new();
        let existing = "---\nname: ui-testing\ndescription: Pre-existing.\n---\nOriginal";
        let dir = fixture.skill("ui-testing", existing);
        provision(&fixture.0).unwrap();
        assert_eq!(fs::read_to_string(dir.join(SKILL_FILE)).unwrap(), existing);

        let redirected = Fixture::new();
        symlink(&fixture.0, redirected.0.join("skills")).unwrap();
        assert!(provision(&redirected.0).is_err());
        assert!(
            redirected
                .call(json!({}))
                .text
                .contains("Android skill storage is unavailable")
        );
        assert!(!fixture.0.join("ui-testing").exists());
    }
}
