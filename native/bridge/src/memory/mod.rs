//! Persistent working memory for the combined `memory` MCP tool.
//!
//! Ported from codex-free's memory.rs, remember.rs, recall.rs and combined.rs.
//! The accompanying LICENSE contains the upstream MIT notice. Android supplies
//! the trusted private single-project directory. Tool callers never choose a path.

use std::collections::BTreeMap;
use std::io::Write;
use std::os::unix::fs::OpenOptionsExt;
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicU64, Ordering};
use std::time::{Duration, SystemTime};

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

/// Read what was stored, degrading to empty rather than erroring: a corrupt or
/// unreadable memory file must not take the whole session down with it.
fn load_memory(directory: &Path) -> Memory {
    let Ok(raw) = std::fs::read_to_string(memory_path(directory)) else {
        return empty_memory(directory);
    };
    let Ok(value) = serde_json::from_str::<serde_json::Value>(&raw) else {
        return empty_memory(directory);
    };
    let Some(obj) = value.as_object() else {
        return empty_memory(directory);
    };

    // Parse leniently, per-field: a single malformed note must not drop the rest,
    // mirroring the TS which filters notes and takes the plan as-is.
    let work_dir = obj
        .get("workDir")
        .and_then(|v| v.as_str())
        .map(String::from)
        .unwrap_or_else(|| directory.to_string_lossy().into_owned());

    let plan = obj
        .get("plan")
        .and_then(|p| serde_json::from_value::<PlanState>(p.clone()).ok());

    let mut notes: BTreeMap<String, MemoryNote> = BTreeMap::new();
    if let Some(notes_obj) = obj.get("notes").and_then(|n| n.as_object()) {
        for (key, note) in notes_obj {
            let Some(note_obj) = note.as_object() else {
                continue;
            };
            let Some(val) = note_obj.get("value").and_then(|v| v.as_str()) else {
                continue;
            };
            let updated_at = match note_obj.get("updated_at") {
                Some(serde_json::Value::String(s)) => s.clone(),
                Some(serde_json::Value::Null) | None => String::new(),
                Some(other) => other.to_string(),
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

    Memory {
        work_dir,
        plan,
        notes,
    }
}

fn lock_path(directory: &Path) -> PathBuf {
    let mut p = memory_path(directory).into_os_string();
    p.push(".lock");
    PathBuf::from(p)
}

// A held lock older than this is assumed to belong to a writer that crashed
// mid-write, and is stolen. A real write here is sub-millisecond.
const LOCK_STALE_MS: u128 = 10_000;
const LOCK_TIMEOUT_MS: u128 = 2_000;
const LOCK_RETRY_MS: u64 = 20;

static ATOMIC_COUNTER: AtomicU64 = AtomicU64::new(0);

fn now_ms() -> u128 {
    SystemTime::now()
        .duration_since(SystemTime::UNIX_EPOCH)
        .map(|d| d.as_millis())
        .unwrap_or(0)
}

/// Take the per-project write lock. Returns whether it was acquired; when it
/// could not be taken within the timeout the caller writes anyway, degrading to
/// last-writer-wins rather than dropping the note.
fn acquire_lock(directory: &Path) -> bool {
    let lock = lock_path(directory);
    if std::fs::create_dir_all(directory).is_err() {
        return false;
    }
    let deadline = std::time::Instant::now() + Duration::from_millis(LOCK_TIMEOUT_MS as u64);
    loop {
        match std::fs::OpenOptions::new()
            .write(true)
            .create_new(true)
            .mode(0o600)
            .open(&lock)
        {
            Ok(mut file) => {
                // The holder record is only a debugging aid; the lock still holds.
                let _ = writeln!(file, "{} {}", std::process::id(), now_ms());
                return true;
            }
            Err(e) if e.kind() == std::io::ErrorKind::AlreadyExists => {
                match std::fs::metadata(&lock).and_then(|m| m.modified()) {
                    Ok(modified) => {
                        let age = SystemTime::now()
                            .duration_since(modified)
                            .map(|d| d.as_millis())
                            .unwrap_or(0);
                        if age > LOCK_STALE_MS {
                            let _ = std::fs::remove_file(&lock);
                        }
                    }
                    Err(_) => {} // vanished or inaccessible; retry after the bounded wait
                }
                if std::time::Instant::now() >= deadline {
                    return false;
                }
                std::thread::sleep(Duration::from_millis(LOCK_RETRY_MS));
            }
            Err(_) => return false,
        }
    }
}

fn release_lock(directory: &Path) {
    let _ = std::fs::remove_file(lock_path(directory));
}

/// Run a read-modify-write of the state file under the write lock.
fn with_memory_lock<T>(directory: &Path, f: impl FnOnce() -> T) -> T {
    let acquired = acquire_lock(directory);
    let result = f();
    if acquired {
        release_lock(directory);
    }
    result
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

    let write = || -> std::io::Result<()> {
        std::fs::create_dir_all(directory)?;
        let json = serde_json::to_string_pretty(memory).unwrap_or_else(|_| "{}".to_string());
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
    with_memory_lock(directory, || {
        remember_locked(directory, key, value, now, save_memory)
    })
}

fn remember_locked(
    directory: &Path,
    key: &str,
    value: &str,
    now: &str,
    save: impl FnOnce(&Path, &Memory) -> bool,
) -> RememberResult {
    let mut memory = load_memory(directory);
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

/// Blocking file I/O, including the upstream lock wait. Dispatch on a blocking worker.
/// Ok/Err carry exactly one MCP text result and its tool-error flag.
pub(crate) fn call(directory: &Path, args: &Value) -> Result<String, String> {
    if args.get("key").is_none() && args.get("value").is_none() {
        return Ok(
            render_memory(&load_memory(directory)).unwrap_or_else(|| NOTHING_REMEMBERED.to_owned())
        );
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
