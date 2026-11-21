use crate::{memory, skills};
use rmcp::model::{CallToolResult, ContentBlock};
use serde_json::Value;
use std::{
    fs,
    path::{Path, PathBuf},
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

pub(crate) type TopicDispatcher = dyn Fn(&str, &Value) -> Result<Value, String> + Send + Sync;

pub(crate) struct AppTools {
    pub(crate) files_dir: PathBuf,
    skills_ready: Mutex<bool>,
    pub(crate) topics: Option<Arc<TopicDispatcher>>,
}

impl AppTools {
    pub(crate) fn open(files_dir: PathBuf, topics: Option<Arc<TopicDispatcher>>) -> Option<Self> {
        if !files_dir.is_absolute() {
            return None;
        }
        let app = Self {
            files_dir,
            skills_ready: Mutex::new(false),
            topics,
        };
        // A Direct Boot listener can precede access to credential-protected files.
        if let Some(files) = app.available_files() {
            let _data = lock_tool_data();
            app.prepare_skills(&files);
        }
        Some(app)
    }

    fn available_files(&self) -> Option<PathBuf> {
        fs::canonicalize(&self.files_dir)
            .ok()
            .filter(|files| files.is_dir())
    }

    fn prepare_skills(&self, files: &Path) -> bool {
        let mut ready = self
            .skills_ready
            .lock()
            .unwrap_or_else(PoisonError::into_inner);
        if !*ready {
            *ready = skills::provision(files).is_ok();
        }
        *ready
    }

    pub(crate) fn call_skills(app: Option<&Self>, args: &Value) -> CallToolResult {
        let result = match app {
            Some(app) => match app.available_files() {
                Some(files) if app.prepare_skills(&files) => skills::call(Some(&files), args),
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
    fn optional_app_storage_can_become_available_without_restarting_the_bridge() {
        let dir = std::env::temp_dir().join(format!("control-store-{}", crate::state::random_id()));
        let app = AppTools::open(dir.clone(), None).unwrap();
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
        let skills = AppTools::call_skills(Some(&app), &empty);
        assert_eq!(skills.is_error, Some(false));
        assert!(dir.join("skills/ui-testing/SKILL.md").is_file());
        assert!(dir.join(".control-skills-initialized").is_file());
        assert_eq!(app.call_memory(&empty).is_error, Some(false));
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
