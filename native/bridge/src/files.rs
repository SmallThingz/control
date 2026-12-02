pub(crate) mod destination;
use serde::{Deserialize, Serialize};
use sha2::{Digest, Sha256};

const READ_DEFAULT: usize = 8192;
const READ_LIMIT: usize = 16 * 1024;
const LIST_DEFAULT: usize = 16;
const LIST_LIMIT: usize = 64;
// Reserve space below the 32 KiB phone result limit for report and claim metadata.
const PAYLOAD_WIRE_BUDGET: usize = 28 * 1024;
const TEXT_LIMIT: usize = 32_768;
const FILE_LIMIT: usize = 8 * 1024 * 1024;
const DIRECTORY_LIMIT: usize = 16_384;

pub(crate) const MAX_TRANSFER_BYTES: u64 = 100 * 1024 * 1024;
pub(crate) const MAX_IMAGE_BYTES: u64 = 5 * 1024 * 1024;

#[derive(Clone, Deserialize, PartialEq, Serialize)]
#[serde(deny_unknown_fields)]
pub struct Attachment {
    pub file_id: String,
    pub download_url: String,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub mime_type: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub file_name: Option<String>,
}

impl std::fmt::Debug for Attachment {
    fn fmt(&self, formatter: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        formatter.write_str("Attachment { .. }")
    }
}

impl Attachment {
    fn valid(&self) -> bool {
        fn text(value: &str, max: usize) -> bool {
            !value.is_empty() && value.len() <= max && !value.chars().any(char::is_control)
        }
        let Ok(url) = url::Url::parse(&self.download_url) else {
            return false;
        };
        text(&self.download_url, 8192)
            && text(&self.file_id, 512)
            && self.mime_type.as_deref().is_none_or(|v| text(v, 255))
            && self.file_name.as_deref().is_none_or(|v| text(v, 1024))
            && url.scheme() == "https"
            && url.port().is_none()
            && url.username().is_empty()
            && url.password().is_none()
            && url.fragment().is_none()
            && url.host_str().is_some_and(|host| {
                host == "oaiusercontent.com" || host.ends_with(".oaiusercontent.com")
            })
    }
}

#[derive(Clone, Copy, Debug, Deserialize, PartialEq, Serialize)]
#[serde(rename_all = "snake_case")]
pub enum TransferKind {
    Upload,
    Download,
    CatImage,
}

impl TransferKind {
    pub fn name(self) -> &'static str {
        match self {
            Self::Upload => "upload",
            Self::Download => "download",
            Self::CatImage => "cat_image",
        }
    }

    pub fn limit(self) -> u64 {
        if self == Self::CatImage {
            MAX_IMAGE_BYTES
        } else {
            MAX_TRANSFER_BYTES
        }
    }
}

#[derive(Clone, Debug, Deserialize, PartialEq, Serialize)]
#[serde(deny_unknown_fields)]
pub struct TransferChannel {
    pub port: u16,
    pub key: String,
}

#[derive(Clone, Debug, Deserialize, PartialEq, Serialize)]
#[serde(tag = "op", rename_all = "snake_case", deny_unknown_fields)]
pub enum FileRequest {
    Cd {
        path: String,
        cwd: String,
    },
    Read {
        path: String,
        #[serde(skip_serializing_if = "Option::is_none")]
        offset: Option<usize>,
        #[serde(skip_serializing_if = "Option::is_none")]
        limit: Option<usize>,
    },
    Context {
        path: String,
        #[serde(skip_serializing_if = "Option::is_none")]
        offset: Option<usize>,
        #[serde(skip_serializing_if = "Option::is_none")]
        limit: Option<usize>,
        #[serde(skip_serializing_if = "Option::is_none")]
        expected_sha256: Option<String>,
    },
    List {
        path: String,
        #[serde(skip_serializing_if = "Option::is_none")]
        offset: Option<usize>,
        #[serde(skip_serializing_if = "Option::is_none")]
        limit: Option<usize>,
    },
    Delete {
        path: String,
        expected_sha256: String,
    },
    Write {
        path: String,
        text: String,
        expected_sha256: String,
    },
    Patch {
        path: String,
        old_text: String,
        new_text: String,
        expected_sha256: String,
    },
    Transfer {
        path: String,
        kind: TransferKind,
        id: String,
        #[serde(skip_serializing_if = "Option::is_none")]
        attachment: Option<Attachment>,
        #[serde(skip_serializing_if = "Option::is_none")]
        expected_sha256: Option<String>,
        #[serde(skip_serializing_if = "Option::is_none")]
        channel: Option<TransferChannel>,
    },
}

impl FileRequest {
    pub fn valid(&self, target: &str) -> bool {
        valid_target(target)
            && self.valid_request()
            && match self {
                Self::Transfer {
                    kind,
                    attachment,
                    channel,
                    ..
                } => channel.is_none() && ((*kind == TransferKind::Upload) == attachment.is_some()),
                _ => true,
            }
    }

    fn valid_request(&self) -> bool {
        let path = self.path();
        if !valid_path(path) || !(path.starts_with('/') || matches!(self, Self::Cd { .. })) {
            return false;
        }
        match self {
            Self::Cd { cwd, .. } => valid_absolute_path(cwd),
            Self::Transfer {
                id,
                kind,
                attachment,
                expected_sha256,
                channel,
                ..
            } => {
                let guard = if *kind == TransferKind::Upload {
                    expected_sha256
                        .as_deref()
                        .is_some_and(|hash| hash == "missing" || valid_hash(hash))
                } else {
                    expected_sha256.is_none()
                };
                valid_hash(id)
                    && guard
                    && path
                        .rsplit('/')
                        .next()
                        .is_some_and(|name| !matches!(name, "" | "." | ".."))
                    && attachment.as_ref().is_none_or(Attachment::valid)
                    && channel
                        .as_ref()
                        .is_none_or(|channel| channel.port != 0 && valid_hash(&channel.key))
            }
            Self::Read { offset, limit, .. } => {
                offset.unwrap_or(0) <= FILE_LIMIT
                    && (4..=READ_LIMIT).contains(&limit.unwrap_or(READ_DEFAULT))
            }
            Self::Context {
                offset,
                limit,
                expected_sha256,
                ..
            } => {
                valid_physical_path(path)
                    && offset.unwrap_or(0) <= FILE_LIMIT
                    && (4..=READ_LIMIT).contains(&limit.unwrap_or(READ_DEFAULT))
                    && expected_sha256
                        .as_deref()
                        .map_or(offset.unwrap_or(0) == 0, valid_hash)
            }
            Self::List { offset, limit, .. } => {
                offset.unwrap_or(0) <= DIRECTORY_LIMIT
                    && (1..=LIST_LIMIT).contains(&limit.unwrap_or(LIST_DEFAULT))
            }
            Self::Delete {
                expected_sha256, ..
            } => valid_physical_path(path) && path != "/" && valid_hash(expected_sha256),
            Self::Write {
                text,
                expected_sha256,
                ..
            } => {
                text.len() <= TEXT_LIMIT
                    && (expected_sha256 == "missing" || valid_hash(expected_sha256))
            }
            Self::Patch {
                old_text,
                new_text,
                expected_sha256,
                ..
            } => {
                !old_text.is_empty()
                    && old_text.len() + new_text.len() <= TEXT_LIMIT
                    && valid_hash(expected_sha256)
            }
        }
    }

    pub(crate) fn path(&self) -> &str {
        match self {
            Self::Cd { path, .. }
            | Self::Read { path, .. }
            | Self::Context { path, .. }
            | Self::List { path, .. }
            | Self::Write { path, .. }
            | Self::Delete { path, .. }
            | Self::Patch { path, .. }
            | Self::Transfer { path, .. } => path,
        }
    }

    pub(crate) fn op(&self) -> &str {
        match self {
            Self::Cd { .. } => "cd",
            Self::Read { .. } => "read",
            Self::Context { .. } => "context",
            Self::List { .. } => "list",
            Self::Write { .. } => "write",
            Self::Delete { .. } => "delete",
            Self::Patch { .. } => "patch",
            Self::Transfer { kind, .. } => kind.name(),
        }
    }
}

fn valid_path(path: &str) -> bool {
    !path.is_empty() && path.len() <= 4096 && !path.chars().any(char::is_control)
}

fn valid_absolute_path(path: &str) -> bool {
    path.starts_with('/') && valid_path(path)
}

fn valid_physical_path(path: &str) -> bool {
    valid_absolute_path(path)
        && (path == "/"
            || path[1..]
                .split('/')
                .all(|part| !matches!(part, "" | "." | "..")))
}

fn valid_target(target: &str) -> bool {
    matches!(target, "android" | "termux" | "root" | "shizuku")
}

fn valid_hash(hash: &str) -> bool {
    hash.len() == 64
        && hash
            .bytes()
            .all(|byte| byte.is_ascii_digit() || (b'a'..=b'f').contains(&byte))
}

fn hash(text: &str) -> String {
    format!("{:x}", Sha256::digest(text.as_bytes()))
}

fn valid_page(offset: usize, count: usize, next: Option<usize>, cap: usize) -> bool {
    offset.checked_add(count).is_some_and(|end| {
        end <= cap && next.is_none_or(|next| count > 0 && next == end && end < cap)
    })
}

#[derive(Clone, Debug, Deserialize, PartialEq, Serialize)]
#[serde(deny_unknown_fields)]
pub struct FileEntry {
    name: String,
    kind: String,
}

impl FileEntry {
    fn wire_size(&self) -> usize {
        escaped_size(&self.name) + 64
    }
}

fn escaped_size(text: &str) -> usize {
    text.chars().map(escaped_char_size).sum()
}

fn escaped_char_size(character: char) -> usize {
    // Count escapes conservatively for both serde_json and Android's JSONObject.
    match character {
        '\u{0}'..='\u{1f}' | '\u{2028}' | '\u{2029}' => 6,
        '"' | '\\' | '/' => 2,
        _ => character.len_utf8(),
    }
}

#[derive(Clone, Debug, Deserialize, PartialEq, Serialize)]
#[serde(deny_unknown_fields)]
pub struct FileResult {
    pub uid: u32,
    op: String,
    status: String,
    #[serde(skip_serializing_if = "Option::is_none")]
    cwd: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    text: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    sha256: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    entries: Option<Vec<FileEntry>>,
    #[serde(skip_serializing_if = "Option::is_none")]
    next_offset: Option<usize>,
    #[serde(skip_serializing_if = "Option::is_none")]
    error: Option<FileError>,
    #[serde(skip_serializing_if = "Option::is_none")]
    transfer_id: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    bytes: Option<u64>,
    #[serde(skip_serializing_if = "Option::is_none")]
    name: Option<String>,
}

impl FileResult {
    pub(crate) fn matches_snapshot(&self, kind: TransferKind, id: &str, sha256: &str) -> bool {
        self.op == kind.name()
            && self.status == "ok"
            && self.transfer_id.as_deref() == Some(id)
            && self.sha256.as_deref() == Some(sha256)
    }

    pub fn physical_cwd(&self) -> Option<&str> {
        if self.op == "cd" && self.status == "ok" {
            self.cwd.as_deref()
        } else {
            None
        }
    }

    pub fn valid(&self, request: &FileRequest, target: &str) -> bool {
        if self.op != request.op()
            || !match target {
                "android" | "termux" => (10_000..=i32::MAX as u32).contains(&self.uid),
                "shizuku" => matches!(self.uid, 0 | 2000),
                "root" => self.uid == 0,
                _ => false,
            }
        {
            return false;
        }
        if self.cwd.is_some() && !matches!(request, FileRequest::Cd { .. }) {
            return false;
        }
        if (self.status != "ok" || !matches!(request, FileRequest::Transfer { .. }))
            && (self.transfer_id.is_some() || self.bytes.is_some() || self.name.is_some())
        {
            return false;
        }
        if self.status == "error" {
            return self.error.is_some()
                && (!matches!(self.error, Some(FileError::CommittedDurabilityUnknown))
                    || matches!(
                        request,
                        FileRequest::Write { .. }
                            | FileRequest::Delete { .. }
                            | FileRequest::Patch { .. }
                            | FileRequest::Transfer {
                                kind: TransferKind::Upload,
                                ..
                            }
                    ))
                && self.cwd.is_none()
                && self.text.is_none()
                && self.sha256.is_none()
                && self.entries.is_none()
                && self.next_offset.is_none();
        }
        if self.status != "ok" || self.error.is_some() {
            return false;
        }
        let has_hash = self.sha256.as_deref().is_some_and(valid_hash);
        match request {
            FileRequest::Transfer { path, kind, id, .. } => {
                has_hash
                    && self.text.is_none()
                    && self.entries.is_none()
                    && self.next_offset.is_none()
                    && self.transfer_id.as_ref() == Some(id)
                    && self.bytes.is_some_and(|bytes| bytes <= kind.limit())
                    && self.name.as_deref() == path.rsplit('/').next()
            }
            FileRequest::Cd { .. } => {
                self.cwd.as_deref().is_some_and(valid_physical_path)
                    && self.text.is_none()
                    && self.sha256.is_none()
                    && self.entries.is_none()
                    && self.next_offset.is_none()
            }
            FileRequest::Read { offset, limit, .. }
            | FileRequest::Context { offset, limit, .. } => {
                let matches_version = match request {
                    FileRequest::Context {
                        expected_sha256: Some(expected),
                        ..
                    } => self.sha256.as_ref() == Some(expected),
                    _ => true,
                };
                matches_version
                    && self.entries.is_none()
                    && has_hash
                    && self.text.as_ref().is_some_and(|text| {
                        text.len() <= limit.unwrap_or(READ_DEFAULT)
                            && escaped_size(text) <= PAYLOAD_WIRE_BUDGET
                            && valid_page(
                                offset.unwrap_or(0),
                                text.len(),
                                self.next_offset,
                                FILE_LIMIT,
                            )
                            && (offset.unwrap_or(0) != 0
                                || self.next_offset.is_some()
                                || self.sha256.as_deref() == Some(hash(text).as_str()))
                    })
            }
            FileRequest::List { offset, limit, .. } => {
                self.text.is_none()
                    && self.sha256.is_none()
                    && self.entries.as_ref().is_some_and(|entries| {
                        entries.len() <= limit.unwrap_or(LIST_DEFAULT)
                            && entries.iter().map(FileEntry::wire_size).sum::<usize>()
                                <= PAYLOAD_WIRE_BUDGET
                            && entries.iter().all(|entry| {
                                !entry.name.is_empty()
                                    && entry.name.len() <= 255
                                    && !entry.name.contains(['\0', '/'])
                                    && entry.name != "."
                                    && entry.name != ".."
                                    && matches!(
                                        entry.kind.as_str(),
                                        "file" | "directory" | "symlink" | "other"
                                    )
                            })
                            && entries.windows(2).all(|pair| pair[0].name < pair[1].name)
                            && valid_page(
                                offset.unwrap_or(0),
                                entries.len(),
                                self.next_offset,
                                DIRECTORY_LIMIT,
                            )
                    })
            }
            FileRequest::Delete {
                expected_sha256, ..
            } => {
                self.sha256.as_ref() == Some(expected_sha256)
                    && self.text.is_none()
                    && self.entries.is_none()
                    && self.next_offset.is_none()
            }
            FileRequest::Write { .. } | FileRequest::Patch { .. } => {
                has_hash
                    && self.text.is_none()
                    && self.entries.is_none()
                    && self.next_offset.is_none()
                    && match request {
                        FileRequest::Write { text, .. } => {
                            self.sha256.as_deref() == Some(hash(text).as_str())
                        }
                        _ => true,
                    }
            }
        }
    }
}

#[derive(Clone, Debug, Deserialize, PartialEq, Serialize)]
#[serde(rename_all = "snake_case")]
enum FileError {
    NotFound,
    PermissionDenied,
    WrongFileType,
    InvalidUtf8,
    InvalidOffset,
    TooLarge,
    Changed,
    ContextMissing,
    ContextAmbiguous,
    Busy,
    Expired,
    MetadataUnsupported,
    /// The new destination was published, but synchronizing its parent failed.
    /// Reconcile the current file; do not assume unchanged or replay blindly.
    CommittedDurabilityUnknown,
    Io,
}

#[cfg(any(target_os = "android", target_os = "linux"))]
mod backend;
#[cfg(any(target_os = "android", target_os = "linux"))]
pub use backend::{HelperRequest, execute};

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    fn assert_page_bounds(op: &str, boundary: usize, content: serde_json::Value) {
        let request = |offset| {
            serde_json::from_value::<FileRequest>(json!({"op":op,"path":"/file","offset":offset}))
                .unwrap()
        };
        let report = |next_offset: Option<usize>| {
            let mut value = content.clone();
            value["op"] = json!(op);
            value["uid"] = json!(10_001);
            value["status"] = json!("ok");
            if let Some(next) = next_offset {
                value["next_offset"] = json!(next);
            }
            serde_json::from_value::<FileResult>(value).unwrap()
        };
        assert!(
            !report(None).valid(&request(boundary), "android"),
            "terminal page exceeds the cap"
        );
        assert!(
            !report(Some(boundary)).valid(&request(boundary - 1), "android"),
            "continued page cannot reach the cap"
        );
        assert!(
            !report(Some(boundary - 2)).valid(&request(boundary - 2), "android"),
            "continued offset must equal the end"
        );
        assert!(
            report(None).valid(&request(boundary - 1), "android"),
            "terminal page can reach the cap"
        );
        assert!(
            report(Some(boundary - 1)).valid(&request(boundary - 2), "android"),
            "continued page can end below the cap"
        );
    }

    #[test]
    fn rejects_read_pages_beyond_file_cap() {
        assert_page_bounds(
            "read",
            FILE_LIMIT,
            json!({"text":"a","sha256":"a".repeat(64)}),
        );
    }

    #[test]
    fn rejects_list_pages_beyond_directory_cap() {
        assert_page_bounds(
            "list",
            DIRECTORY_LIMIT,
            json!({"entries":[{"name":"a","kind":"file"}]}),
        );
    }

    #[test]
    fn delete_requires_an_exact_path_and_digest() {
        let mut request = serde_json::json!({"op":"delete", "path":"/tmp/item"});
        assert!(serde_json::from_value::<FileRequest>(request.clone()).is_err());
        request["expected_sha256"] = "missing".into();
        let parse = |request| serde_json::from_value::<FileRequest>(request).unwrap();
        assert!(!parse(request.clone()).valid("root"));
        request["expected_sha256"] = hash("item").into();
        assert!(parse(request.clone()).valid("root"));
        for path in ["/", "/tmp/item/", "/tmp/../item", "item"] {
            request["path"] = path.into();
            assert!(!parse(request.clone()).valid("root"));
        }
    }

    #[test]
    fn write_receipt_hash_matches_requested_utf8() {
        let request = FileRequest::Write {
            path: "/file".into(),
            text: "abc".into(),
            expected_sha256: "missing".into(),
        };
        let report = |sha256: String| {
            serde_json::from_value::<FileResult>(json!({
                "uid":10_001,"op":"write","status":"ok","sha256":sha256
            }))
            .unwrap()
        };
        assert!(!report("a".repeat(64)).valid(&request, "android"));
        assert!(
            report("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad".into())
                .valid(&request, "android")
        );
    }

    #[test]
    fn complete_read_receipt_hash_matches_observed_utf8() {
        let request = FileRequest::Read {
            path: "/file".into(),
            offset: None,
            limit: None,
        };
        let report = |sha256: String| {
            serde_json::from_value::<FileResult>(json!({
                "uid":10_001,"op":"read","status":"ok","text":"abc","sha256":sha256
            }))
            .unwrap()
        };
        assert!(!report("a".repeat(64)).valid(&request, "android"));
        assert!(
            report("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad".into())
                .valid(&request, "android")
        );
    }

    #[test]
    fn publication_errors_round_trip_only_for_mutating_operations() {
        let error = "committed_durability_unknown";
        for (request, allowed) in [
            (
                json!({"op":"write","path":"/file","text":"new","expected_sha256":"missing"}),
                true,
            ),
            (
                json!({"op":"patch","path":"/file","old_text":"old","new_text":"new","expected_sha256":"a".repeat(64)}),
                true,
            ),
            (
                json!({"op":"transfer","kind":"upload","path":"/file","id":"a".repeat(64)}),
                true,
            ),
            (
                json!({"op":"transfer","kind":"download","path":"/file","id":"a".repeat(64)}),
                false,
            ),
            (json!({"op":"read","path":"/file"}), false),
            (json!({"op":"list","path":"/directory"}), false),
            (json!({"op":"cd","path":"/directory","cwd":"/"}), false),
        ] {
            let request: FileRequest = serde_json::from_value(request).unwrap();
            let report = json!({"uid":10_001,"op":request.op(),"status":"error","error":error});
            let parsed: FileResult = serde_json::from_value(report.clone()).unwrap();
            assert_eq!(parsed.valid(&request, "android"), allowed, "{report}");
            assert_eq!(serde_json::to_value(parsed).unwrap(), report);
        }
    }
}
