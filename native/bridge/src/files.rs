use serde::{Deserialize, Serialize};

const READ_DEFAULT: usize = 8192;
const READ_LIMIT: usize = 16 * 1024;
const LIST_DEFAULT: usize = 16;
const LIST_LIMIT: usize = 64;
// Reserve space below the 32 KiB phone result limit for report and claim metadata.
const PAYLOAD_WIRE_BUDGET: usize = 28 * 1024;
const TEXT_LIMIT: usize = 32_768;
const FILE_LIMIT: usize = 8 * 1024 * 1024;
const DIRECTORY_LIMIT: usize = 16_384;

#[derive(Clone, Debug, Deserialize, PartialEq, Serialize)]
#[serde(tag = "op", rename_all = "snake_case", deny_unknown_fields)]
pub enum FileRequest {
    Read {
        path: String,
        #[serde(skip_serializing_if = "Option::is_none")]
        offset: Option<usize>,
        #[serde(skip_serializing_if = "Option::is_none")]
        limit: Option<usize>,
    },
    List {
        path: String,
        #[serde(skip_serializing_if = "Option::is_none")]
        offset: Option<usize>,
        #[serde(skip_serializing_if = "Option::is_none")]
        limit: Option<usize>,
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
}

impl FileRequest {
    pub fn valid(&self, target: &str) -> bool {
        valid_target(target) && self.valid_request()
    }

    fn valid_request(&self) -> bool {
        let path = self.path();
        if !path.starts_with('/') || path.len() > 4096 || path.chars().any(char::is_control) {
            return false;
        }
        match self {
            Self::Read { offset, limit, .. } => {
                offset.unwrap_or(0) <= FILE_LIMIT
                    && (4..=READ_LIMIT).contains(&limit.unwrap_or(READ_DEFAULT))
            }
            Self::List { offset, limit, .. } => {
                offset.unwrap_or(0) <= DIRECTORY_LIMIT
                    && (1..=LIST_LIMIT).contains(&limit.unwrap_or(LIST_DEFAULT))
            }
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

    fn path(&self) -> &str {
        match self {
            Self::Read { path, .. }
            | Self::List { path, .. }
            | Self::Write { path, .. }
            | Self::Patch { path, .. } => path,
        }
    }

    fn op(&self) -> &str {
        match self {
            Self::Read { .. } => "read",
            Self::List { .. } => "list",
            Self::Write { .. } => "write",
            Self::Patch { .. } => "patch",
        }
    }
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
    text: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    sha256: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    entries: Option<Vec<FileEntry>>,
    #[serde(skip_serializing_if = "Option::is_none")]
    next_offset: Option<usize>,
    #[serde(skip_serializing_if = "Option::is_none")]
    error: Option<FileError>,
}

impl FileResult {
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
        if self.status == "error" {
            return self.error.is_some()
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
            FileRequest::Read { offset, limit, .. } => {
                self.entries.is_none()
                    && has_hash
                    && self.text.as_ref().is_some_and(|text| {
                        text.len() <= limit.unwrap_or(READ_DEFAULT)
                            && escaped_size(text) <= PAYLOAD_WIRE_BUDGET
                            && self.next_offset.is_none_or(|next| {
                                !text.is_empty()
                                    && next <= FILE_LIMIT
                                    && offset.unwrap_or(0).checked_add(text.len()) == Some(next)
                            })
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
                            && self.next_offset.is_none_or(|next| {
                                !entries.is_empty()
                                    && next <= DIRECTORY_LIMIT
                                    && offset.unwrap_or(0).checked_add(entries.len()) == Some(next)
                            })
                    })
            }
            FileRequest::Write { .. } | FileRequest::Patch { .. } => {
                has_hash
                    && self.text.is_none()
                    && self.entries.is_none()
                    && self.next_offset.is_none()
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
    Io,
}

#[cfg(any(target_os = "android", target_os = "linux"))]
mod backend;
#[cfg(any(target_os = "android", target_os = "linux"))]
pub use backend::{HelperRequest, execute};
