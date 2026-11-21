use crate::{memory, skills};
use rmcp::model::{CallToolResult, ContentBlock};
use serde_json::Value;
use std::{
    fs,
    path::PathBuf,
    sync::{Arc, PoisonError, RwLock, RwLockReadGuard},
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
    skills_ready: bool,
    pub(crate) topics: Option<Arc<TopicDispatcher>>,
}

impl AppTools {
    pub(crate) fn open(files_dir: PathBuf, topics: Option<Arc<TopicDispatcher>>) -> Option<Self> {
        if !files_dir.is_absolute() {
            return None;
        }
        let files_dir = fs::canonicalize(files_dir).ok()?;
        if !files_dir.is_dir() {
            return None;
        }
        let skills_ready = {
            let _data = lock_tool_data();
            skills::provision(&files_dir).is_ok()
        };
        Some(Self {
            files_dir,
            skills_ready,
            topics,
        })
    }

    pub(crate) fn call_skills(app: Option<&Self>, args: &Value) -> CallToolResult {
        let result = match app {
            Some(app) if app.skills_ready => skills::call(Some(&app.files_dir), args),
            Some(app) => skills::call_uninitialized(&app.files_dir, args),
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
        match memory::call(&self.files_dir, args) {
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
