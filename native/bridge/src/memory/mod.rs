//! Persistent working memory for the combined `memory` MCP tool.
//!
//! Ported from codex-free's memory.rs, remember.rs, recall.rs and combined.rs.
//! The accompanying LICENSE contains the upstream MIT notice. Android supplies
//! the trusted private single-project directory. Tool callers never choose a path.

use std::collections::BTreeMap;
use std::fs::File;
use std::io::{self, Read, Write};
use std::os::fd::AsRawFd;
use std::os::unix::fs::OpenOptionsExt;
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicU64, Ordering};
use std::time::{Duration, Instant};

use serde::{Deserialize, Serialize};
use serde_json::{Value, json};

pub(crate) const DESCRIPTION: &str = "Read saved notes and plan with no arguments. Provide key and value to save or replace a note; an empty value deletes that key.";
const NOTHING_REMEMBERED: &str =
    "Nothing remembered for this project yet. This is a fresh start, not a lost history.";
const DEFAULT_MEMORY_MAX_BYTES: usize = 16_384;
const MEMORY_FILENAME: &str = "memory.json";

#[derive(Debug, Clone, Copy, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
enum PlanStepStatus {
    Pending,
    InProgress,
    Completed,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
struct PlanItem {
    step: String,
    status: PlanStepStatus,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
struct PlanState {
    #[serde(skip_serializing_if = "Option::is_none", default)]
    explanation: Option<String>,
    plan: Vec<PlanItem>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
struct MemoryNote {
    value: String,
    updated_at: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
struct Memory {
    #[serde(rename = "workDir")]
    work_dir: String,
    #[serde(default)]
    plan: Option<PlanState>,
    #[serde(default)]
    notes: BTreeMap<String, MemoryNote>,
}

fn memory_path(directory: &Path) -> PathBuf {
    directory.join(MEMORY_FILENAME)
}

fn empty_memory(directory: &Path) -> Memory {
    Memory {
        work_dir: directory.to_string_lossy().into_owned(),
        plan: None,
        notes: BTreeMap::new(),
    }
}

/// Read an atomically published snapshot. Only a missing file is a fresh start.
/// Recall can display valid fields from legacy snapshots with malformed entries.
fn load_memory(directory: &Path, for_write: bool) -> Result<Memory, String> {
    let path = memory_path(directory);
    let read_error = |e| format!("Could not read saved memory at {}: {e}", path.display());
    let invalid = || format!("Saved memory at {} has an invalid format.", path.display());
    let mut file = match std::fs::OpenOptions::new()
        .read(true)
        .custom_flags(libc::O_NOFOLLOW | libc::O_NONBLOCK)
        .open(&path)
    {
        Ok(file) => file,
        Err(e) if e.kind() == io::ErrorKind::NotFound => return Ok(empty_memory(directory)),
        Err(e) => return Err(read_error(e)),
    };
    if !file.metadata().map_err(read_error)?.is_file() {
        return Err(format!(
            "Saved memory at {} must be a regular file.",
            path.display()
        ));
    }
    let mut raw = String::new();
    file.read_to_string(&mut raw).map_err(read_error)?;
    let value: Value = serde_json::from_str(&raw).map_err(|_| invalid())?;
    let obj = value.as_object().ok_or_else(invalid)?;

    let work_dir = obj.get("workDir").and_then(Value::as_str);
    let plan_value = obj.get("plan").filter(|plan| !plan.is_null());
    let plan = plan_value.and_then(|p| serde_json::from_value::<PlanState>(p.clone()).ok());
    let note_value = obj.get("notes");
    let note_entries = note_value.and_then(Value::as_object);
    let mut malformed = (obj.contains_key("workDir") && work_dir.is_none())
        || (plan_value.is_some() && plan.is_none())
        || (note_value.is_some() && note_entries.is_none());

    let mut notes = BTreeMap::new();
    if let Some(entries) = note_entries {
        for (key, note) in entries {
            let Some(val) = note.get("value").and_then(Value::as_str) else {
                malformed = true;
                continue;
            };
            let updated_at = match note.get("updated_at") {
                Some(Value::String(s)) => s.clone(),
                Some(Value::Null) | None => String::new(),
                Some(other) => {
                    malformed = true;
                    other.to_string()
                }
            };
            notes.insert(
                key.clone(),
                MemoryNote {
                    value: val.to_string(),
                    updated_at,
                },
            );
        }
    }

    if malformed && (for_write || (notes.is_empty() && plan.is_none())) {
        return Err(invalid());
    }

    Ok(Memory {
        work_dir: work_dir
            .map(String::from)
            .unwrap_or_else(|| directory.to_string_lossy().into_owned()),
        plan,
        notes,
    })
}

const LOCK_TIMEOUT: Duration = Duration::from_secs(2);
const LOCK_RETRY: Duration = Duration::from_millis(20);

static ATOMIC_COUNTER: AtomicU64 = AtomicU64::new(0);

struct MemoryLock(File);

impl MemoryLock {
    // The directory inode stays the same across atomic replacements of memory.json.
    fn acquire(directory: &Path) -> Result<Self, String> {
        let storage_error = |e| {
            format!(
                "Could not lock memory storage at {}: {e}",
                directory.display()
            )
        };
        std::fs::create_dir_all(directory).map_err(storage_error)?;
        let file = std::fs::OpenOptions::new()
            .read(true)
            .custom_flags(libc::O_DIRECTORY | libc::O_NOFOLLOW)
            .open(directory)
            .map_err(storage_error)?;
        let deadline = Instant::now() + LOCK_TIMEOUT;
        loop {
            // SAFETY: file owns a valid descriptor for the lifetime of the lock.
            if unsafe { libc::flock(file.as_raw_fd(), libc::LOCK_EX | libc::LOCK_NB) } == 0 {
                return Ok(Self(file));
            }
            let error = io::Error::last_os_error();
            match error.kind() {
                io::ErrorKind::WouldBlock | io::ErrorKind::Interrupted => {}
                _ => return Err(storage_error(error)),
            }
            let remaining = deadline.saturating_duration_since(Instant::now());
            if remaining.is_zero() {
                return Err("Memory is busy. Retry the note change.".to_owned());
            }
            std::thread::sleep(remaining.min(LOCK_RETRY));
        }
    }
}

impl Drop for MemoryLock {
    fn drop(&mut self) {
        // Unlock even if a forked child still has the descriptor open before exec.
        unsafe { libc::flock(self.0.as_raw_fd(), libc::LOCK_UN) };
    }
}

/// Write memory back atomically. Returns false when persistence failed, never
/// panics. The write goes to a per-process temp file that is flushed and then
/// renamed over the target.
fn save_memory(directory: &Path, memory: &Memory) -> bool {
    let target = memory_path(directory);
    let counter = ATOMIC_COUNTER.fetch_add(1, Ordering::SeqCst);
    let mut tmp = target.clone().into_os_string();
    tmp.push(format!(".tmp.{}.{}", std::process::id(), counter));
    let tmp = PathBuf::from(tmp);

    let Ok(json) = serde_json::to_string_pretty(memory) else {
        return false;
    };
    let write = || -> io::Result<()> {
        std::fs::create_dir_all(directory)?;
        {
            let mut file = std::fs::OpenOptions::new()
                .write(true)
                .create(true)
                .truncate(true)
                .mode(0o600)
                .custom_flags(libc::O_NOFOLLOW)
                .open(&tmp)?;
            file.write_all(json.as_bytes())?;
            file.write_all(b"\n")?;
            file.sync_all()?;
        }
        std::fs::rename(&tmp, &target)?;
        Ok(())
    };

    match write() {
        Ok(()) => true,
        Err(_) => {
            let _ = std::fs::remove_file(&tmp);
            false
        }
    }
}

fn notes_bytes(notes: &BTreeMap<String, MemoryNote>) -> usize {
    notes
        .iter()
        .map(|(key, note)| key.len() + note.value.len())
        .sum()
}

#[derive(Debug, Clone)]
struct RememberResult {
    ok: bool,
    message: String,
}

/// Set, replace or drop one note. An empty value removes the key. Over budget is
/// a rejected write rather than a silent eviction.
fn remember(directory: &Path, key: &str, value: &str, now: &str) -> RememberResult {
    let _lock = match MemoryLock::acquire(directory) {
        Ok(lock) => lock,
        Err(message) => return RememberResult { ok: false, message },
    };
    remember_locked(directory, key, value, now, save_memory)
}

fn remember_locked(
    directory: &Path,
    key: &str,
    value: &str,
    now: &str,
    save: impl FnOnce(&Path, &Memory) -> bool,
) -> RememberResult {
    let mut memory = match load_memory(directory, true) {
        Ok(memory) => memory,
        Err(message) => return RememberResult { ok: false, message },
    };
    let trimmed_key = key.trim().to_string();

    if value.trim().is_empty() {
        if !memory.notes.contains_key(&trimmed_key) {
            return RememberResult {
                ok: false,
                message: format!("No note named {trimmed_key:?} to remove."),
            };
        }
        memory.notes.remove(&trimmed_key);
        let stored = save(directory, &memory);
        return RememberResult {
            ok: stored,
            message: if stored {
                format!("Removed note {trimmed_key:?}.")
            } else {
                format!(
                    "Could not write memory to {}; the note {trimmed_key:?} was not removed.",
                    memory_path(directory).display()
                )
            },
        };
    }

    let mut candidate = memory.notes.clone();
    candidate.insert(
        trimmed_key.clone(),
        MemoryNote {
            value: value.to_string(),
            updated_at: now.to_string(),
        },
    );
    let budget = DEFAULT_MEMORY_MAX_BYTES;
    let size = notes_bytes(&candidate);
    if size > budget {
        let existing: Vec<&String> = memory.notes.keys().collect();
        let keys = if existing.is_empty() {
            "none".to_string()
        } else {
            existing
                .iter()
                .map(|k| k.as_str())
                .collect::<Vec<_>>()
                .join(", ")
        };
        return RememberResult {
            ok: false,
            message: format!(
                "Note rejected: notes would total {size} bytes, over the {budget}-byte budget. \
                 Remove or shorten one first by calling remember with an empty value. Current keys: {keys}."
            ),
        };
    }

    memory.notes = candidate;
    let stored = save(directory, &memory);
    RememberResult {
        ok: stored,
        message: if stored {
            format!("Remembered {trimmed_key:?} ({size}/{budget} bytes used).")
        } else {
            format!(
                "Could not write memory to {}; the note is not saved.",
                memory_path(directory).display()
            )
        },
    }
}

/// Render memory for a model that may have lost the conversation it came from,
/// so it reads as a handover rather than a data dump.
fn render_memory(memory: &Memory) -> Option<String> {
    let mut sections: Vec<String> = Vec::new();

    if let Some(plan) = &memory.plan
        && !plan.plan.is_empty()
    {
        let mut lines: Vec<String> = Vec::new();
        lines.push("Plan in progress:".to_string());
        // An empty-string explanation is falsy in the TS and is not rendered.
        if let Some(explanation) = &plan.explanation
            && !explanation.is_empty()
        {
            lines.push(explanation.clone());
        }
        for item in &plan.plan {
            let marker = match item.status {
                PlanStepStatus::InProgress => "[~]",
                PlanStepStatus::Completed => "[x]",
                PlanStepStatus::Pending => "[ ]",
            };
            lines.push(format!("{marker} {}", item.step));
        }
        let done = plan
            .plan
            .iter()
            .filter(|i| matches!(i.status, PlanStepStatus::Completed))
            .count();
        lines.push(format!("{done}/{} steps completed", plan.plan.len()));
        sections.push(lines.join("\n"));
    }

    if !memory.notes.is_empty() {
        let mut lines: Vec<String> = vec!["Notes:".to_string()];
        // BTreeMap already iterates keys in sorted order.
        for (key, note) in &memory.notes {
            lines.push(format!("- {key}: {}", note.value));
        }
        sections.push(lines.join("\n"));
    }

    if sections.is_empty() {
        None
    } else {
        Some(sections.join("\n\n"))
    }
}

pub(crate) fn schema() -> Value {
    json!({
        "type": "object",
        "properties": {
            "key": {
                "type": "string",
                "description": "Short stable identifier, e.g. \"auth-approach\" or \"why-not-esm\". Reusing a key overwrites that note."
            },
            "value": {
                "type": "string",
                "description": "The note itself, in a sentence or two. Empty removes the key."
            }
        },
        "required": [],
        "additionalProperties": false
    })
}

/// Blocking file I/O, including the write lock wait. Dispatch on a blocking worker.
/// Ok/Err carry exactly one MCP text result and its tool-error flag.
pub(crate) fn call(directory: &Path, args: &Value) -> Result<String, String> {
    if args.get("key").is_none() && args.get("value").is_none() {
        let memory = load_memory(directory, false)?;
        return Ok(render_memory(&memory).unwrap_or_else(|| NOTHING_REMEMBERED.to_owned()));
    }
    let (Some(key), Some(value)) = (
        args.get("key").and_then(Value::as_str),
        args.get("value").and_then(Value::as_str),
    ) else {
        return Err("Both key and value must be strings when saving a note".to_owned());
    };
    if key.trim().is_empty() {
        return Err("key must be a non-empty string".to_owned());
    }
    let now = chrono::Utc::now().to_rfc3339();
    let result = remember(directory, key, value, &now);
    if result.ok {
        Ok(result.message)
    } else {
        Err(result.message)
    }
}

#[cfg(test)]
mod tests;
