use crate::{memory, skills};
use rmcp::model::{CallToolResult, ContentBlock};
use serde_json::Value;
use std::{
    fs,
    path::PathBuf,
    sync::{Arc, Mutex, PoisonError, RwLock, RwLockReadGuard},
};

// Transfers need a stable view of the private stores. Tool calls can still run concurrently.
static TOOL_DATA: RwLock<()> = RwLock::new(());

pub(crate) fn lock_tool_data() -> RwLockReadGuard<'static, ()> {
    TOOL_DATA.read().unwrap_or_else(PoisonError::into_inner)
}

#[cfg(any(target_os = "android", test))]
pub(crate) fn with_exclusive_tool_data(action: impl FnOnce()) {
    let _guard = TOOL_DATA.write().unwrap_or_else(PoisonError::into_inner);
    action();
}

pub(crate) type FileSnapshotAuthority = dyn Fn(&str, &str, u32) -> bool + Send + Sync;
pub(crate) type FileSnapshotRetirement = dyn Fn(&str) + Send + Sync;
pub(crate) type TopicDispatcher = dyn Fn(&str, &Value) -> Result<Value, String> + Send + Sync;

pub(crate) struct AppTools {
    pub(crate) files_dir: PathBuf,
    skills_ready: Mutex<bool>,
    pub(crate) topics: Option<Arc<TopicDispatcher>>,
    pub(crate) snapshot_authority: Option<Arc<FileSnapshotAuthority>>,
    pub(crate) snapshot_retirement: Option<Arc<FileSnapshotRetirement>>,
}

impl AppTools {
    pub(crate) fn open(files_dir: PathBuf, topics: Option<Arc<TopicDispatcher>>) -> Option<Self> {
        if !files_dir.is_absolute() {
            return None;
        }
        Some(Self {
            files_dir,
            skills_ready: Mutex::new(false),
            topics,
            snapshot_authority: None,
            snapshot_retirement: None,
        })
    }

    pub(crate) fn retire_snapshot(&self, id: &str) {
        if let Some(retire) = &self.snapshot_retirement {
            retire(id);
        } else {
            crate::binary_transfer::retire_snapshot(&self.files_dir, id);
        }
    }

    fn available_files(&self) -> Option<PathBuf> {
        fs::canonicalize(&self.files_dir)
            .ok()
            .filter(|files| files.is_dir())
    }

    // Only listener startup and the Android unlock event provision files.
    pub(crate) fn prepare_storage(&self) {
        let _data = lock_tool_data();
        let mut ready = self
            .skills_ready
            .lock()
            .unwrap_or_else(PoisonError::into_inner);
        if !*ready {
            *ready = self
                .available_files()
                .is_some_and(|files| skills::provision(&files).is_ok());
        }
    }

    fn skills_ready(&self) -> bool {
        *self
            .skills_ready
            .lock()
            .unwrap_or_else(PoisonError::into_inner)
    }

    pub(crate) fn call_skills(app: Option<&Self>, args: &Value) -> CallToolResult {
        let result = match app {
            Some(app) => match app.available_files() {
                Some(files) if app.skills_ready() => skills::call(Some(&files), args),
                Some(files) => skills::call_uninitialized(&files, args),
                None => skills::call_uninitialized(&app.files_dir, args),
            },
            None => skills::call(None, args),
        };
        match result {
            Ok(reply) => {
                let mut result = CallToolResult::success(vec![ContentBlock::text(reply.text)]);
                result.structured_content = reply.structured;
                result
            }
            Err(error) => tool_error(error),
        }
    }

    pub(crate) fn call_memory(&self, args: &Value) -> CallToolResult {
        let Some(files) = self.available_files() else {
            return tool_error("App memory storage is unavailable.");
        };
        match memory::call(&files, args) {
            Ok(text) => CallToolResult::success(vec![ContentBlock::text(text)]),
            Err(error) => tool_error(error),
        }
    }
}

pub(crate) fn tool_error(text: impl Into<String>) -> CallToolResult {
    CallToolResult::error(vec![ContentBlock::text(text.into())])
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::sync::TryLockError;

    #[test]
    fn snapshot_retirement_uses_the_app_storage_ledger() {
        let retired = Arc::new(Mutex::new(Vec::new()));
        let sink = retired.clone();
        let mut app = AppTools::open(std::env::temp_dir(), None).unwrap();
        app.snapshot_retirement = Some(Arc::new(move |id| {
            sink.lock().unwrap().push(id.to_owned());
        }));
        app.retire_snapshot("owned-snapshot");
        assert_eq!(*retired.lock().unwrap(), ["owned-snapshot"]);
    }

    #[test]
    fn optional_app_storage_can_become_available_without_restarting_the_bridge() {
        let dir = std::env::temp_dir().join(format!("control-store-{}", crate::state::random_id()));
        let app = AppTools::open(dir.clone(), None).unwrap();
        app.prepare_storage();
        assert!(!dir.exists());
        let empty = serde_json::json!({});
        assert_eq!(app.call_memory(&empty).is_error, Some(true));
        let guide =
            AppTools::call_skills(Some(&app), &serde_json::json!({"name": "create-skills"}));
        assert_eq!(guide.is_error, Some(false));
        assert!(
            serde_json::to_string(&guide)
                .unwrap()
                .contains(dir.to_str().unwrap())
        );

        fs::create_dir(&dir).unwrap();
        let _ = AppTools::call_skills(Some(&app), &empty);
        assert!(!dir.join("skills").exists());
        // Simulate credential-protected storage becoming accessible after Direct Boot.
        app.prepare_storage();
        let skills = AppTools::call_skills(Some(&app), &empty);
        assert_eq!(skills.is_error, Some(false));
        assert!(dir.join("skills/ui-testing/SKILL.md").is_file());
        assert!(dir.join(".control-skills-initialized").is_file());
        assert_eq!(app.call_memory(&empty).is_error, Some(false));
        fs::remove_file(dir.join("skills/ui-testing/SKILL.md")).unwrap();
        app.prepare_storage();
        let _ = AppTools::call_skills(Some(&app), &empty);
        assert!(!dir.join("skills/ui-testing/SKILL.md").exists());
        fs::remove_dir_all(dir).unwrap();
    }

    #[test]
    fn transfer_gate_excludes_tool_calls_until_the_transfer_finishes() {
        let call = lock_tool_data();
        assert!(matches!(
            TOOL_DATA.try_write(),
            Err(TryLockError::WouldBlock)
        ));
        drop(call);
        with_exclusive_tool_data(|| {
            assert!(matches!(
                TOOL_DATA.try_read(),
                Err(TryLockError::WouldBlock)
            ));
        });
        assert!(TOOL_DATA.try_read().is_ok());
    }
}
