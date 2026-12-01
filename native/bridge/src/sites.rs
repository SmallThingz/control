//! App-private mini-sites managed through the authenticated Android action queue.
use serde::{Deserialize, Serialize};
use serde_json::{Map, Value};

pub const MAX_PUT_BYTES: usize = 32 * 1024;
pub const MAX_STORED_BYTES: usize = 512 * 1024;
pub const READ_BYTES: usize = 4096;
const LIST_SIZE: usize = 16;
pub const ID_PATTERN: &str = "^[a-z0-9]+(?:-[a-z0-9]+)*$";

fn valid_id(id: &str) -> bool {
    id.len() <= 64
        && id.split('-').all(|part| {
            !part.is_empty()
                && part
                    .bytes()
                    .all(|b| b.is_ascii_lowercase() || b.is_ascii_digit())
        })
}

fn lower_hex(value: &str, length: usize) -> bool {
    value.len() == length
        && value
            .bytes()
            .all(|b| b.is_ascii_digit() || matches!(b, b'a'..=b'f'))
}

// Mirror the viewer's browserAppHost for the saved per-installation identity.
fn valid_origin(origin: &str) -> bool {
    origin
        .strip_prefix("https://")
        .and_then(|host| host.strip_suffix("-control-app.invalid"))
        .is_some_and(|token| lower_hex(token, 32))
}

fn valid_title(title: &str) -> bool {
    title.len() <= 256 && !title.trim().is_empty() && !title.chars().any(char::is_control)
}

#[derive(Clone, Serialize, Deserialize)]
#[serde(tag = "op", rename_all = "snake_case", deny_unknown_fields)]
pub enum SiteRequest {
    List {
        #[serde(skip_serializing_if = "Option::is_none")]
        after: Option<String>,
    },
    Read {
        id: String,
        #[serde(default)]
        offset: usize,
    },
    Put {
        id: String,
        title: String,
        html: String,
    },
    Remove {
        id: String,
    },
}

impl SiteRequest {
    pub fn parse(args: Map<String, Value>) -> Result<Self, &'static str> {
        if args.values().any(Value::is_null) {
            return Err("Mini-site arguments cannot be null");
        }
        let request: Self = serde_json::from_value(Value::Object(args))
            .map_err(|_| "Invalid mini-site arguments")?;
        request.validate()?;
        Ok(request)
    }

    pub fn validate(&self) -> Result<(), &'static str> {
        let id = match self {
            Self::List { after } => after.as_deref(),
            Self::Read { id, .. } | Self::Put { id, .. } | Self::Remove { id } => Some(id.as_str()),
        };
        if id.is_some_and(|id| !valid_id(id)) {
            return Err(
                "Use a mini-site ID of 1–64 lowercase ASCII letters or digits, separated by single hyphens",
            );
        }
        match self {
            Self::Read { offset, .. } if *offset > MAX_STORED_BYTES => {
                Err("Invalid UTF-8 byte offset")
            }
            Self::Put { title, .. } if !valid_title(title) => {
                Err("Use a nonblank title of up to 256 UTF-8 bytes without control characters")
            }
            Self::Put { html, .. } if !(1..=MAX_PUT_BYTES).contains(&html.len()) => {
                Err("HTML must be 1–32768 UTF-8 bytes")
            }
            _ => Ok(()),
        }
    }
}

#[derive(Clone, PartialEq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct Summary {
    id: String,
    title: String,
}

#[derive(Clone, PartialEq, Serialize, Deserialize)]
#[serde(tag = "op", rename_all = "snake_case", deny_unknown_fields)]
pub enum SiteResult {
    List {
        sites: Vec<Summary>,
        next_after: Option<String>,
    },
    Read {
        id: String,
        title: String,
        html: String,
        offset: usize,
        total_bytes: usize,
        next_offset: Option<usize>,
        origin: String,
        sha256: String,
    },
    Put {
        id: String,
        title: String,
    },
    Remove {
        id: String,
        removed: bool,
    },
    Error {
        error: SiteError,
    },
}

#[derive(Clone, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum SiteError {
    NotFound,
    InvalidOffset,
    LibraryFull,
}

impl SiteResult {
    pub fn valid(&self, request: &SiteRequest) -> bool {
        match (self, request) {
            (Self::List { sites, next_after }, SiteRequest::List { after }) => {
                sites.len() <= LIST_SIZE
                    && sites
                        .iter()
                        .all(|s| valid_id(&s.id) && valid_title(&s.title))
                    && sites.windows(2).all(|s| s[0].id < s[1].id)
                    && after
                        .as_ref()
                        .zip(sites.first())
                        .is_none_or(|(a, s)| *a < s.id)
                    && next_after.as_ref().is_none_or(|next| {
                        sites.len() == LIST_SIZE && sites.last().is_some_and(|s| s.id == *next)
                    })
            }
            (
                Self::Read {
                    id,
                    title,
                    html,
                    offset,
                    next_offset,
                    total_bytes,
                    origin,
                    sha256,
                },
                SiteRequest::Read {
                    id: requested,
                    offset: start,
                },
            ) => {
                if id != requested
                    || offset != start
                    || !valid_title(title)
                    || html.len() > READ_BYTES
                    || !(1..=MAX_STORED_BYTES).contains(total_bytes)
                    || offset > total_bytes
                    || !valid_origin(origin)
                    || !lower_hex(sha256, 64)
                {
                    return false;
                }
                let end = offset + html.len();
                end <= *total_bytes
                    && (end == *total_bytes || html.len() >= READ_BYTES - 3)
                    && *next_offset == (end < *total_bytes).then_some(end)
            }
            (
                Self::Put { id, title },
                SiteRequest::Put {
                    id: requested,
                    title: expected,
                    ..
                },
            ) => id == requested && title == expected,
            (Self::Remove { id, .. }, SiteRequest::Remove { id: requested }) => id == requested,
            (
                Self::Error {
                    error: SiteError::NotFound | SiteError::InvalidOffset,
                },
                SiteRequest::Read { .. },
            )
            | (
                Self::Error {
                    error: SiteError::LibraryFull,
                },
                SiteRequest::Put { .. },
            ) => true,
            _ => false,
        }
    }
}
