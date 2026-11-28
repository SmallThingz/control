//! Bounded host harness: compile the actual gate, HTTP auth, OAuth, store and Hub.
//! Run only pending_oauth::tests and the existing native owned-stop test.
//! Listener/JNI/app-tool integration is not qualified.
#![allow(dead_code, unused_imports)]
#[path = "../../src/bridge_keys.rs"] mod bridge_keys;
#[path = "../../src/http_auth.rs"] mod http_auth;
#[path = "../../src/pending_oauth.rs"] mod pending_oauth;
#[path = "../../src/oauth.rs"] mod oauth;
#[path = "../../src/state.rs"] mod state;
#[path = "../../src/files.rs"] mod files;
#[path = "../../src/process.rs"] mod process;
#[path = "../../src/report.rs"] mod report;
#[path = "../../src/submissions.rs"] mod submissions;
#[path = "../../src/user_request.rs"] mod user_request;
#[path = "../../src/mcp_provider.rs"] mod mcp_provider;
#[path = "../../src/bridge_auth.rs"] mod bridge_auth;
#[path = "../../src/android_topics.rs"] mod android_topics;
#[path = "../../src/lifecycle.rs"] mod lifecycle;
use bridge_keys::valid_token;
use http_auth::authenticated_mcp;

// These unrelated boundaries are referenced while compiling other modules'
// tests. A selected guard test reaching either boundary must fail, never pass.
mod binary_transfer {
    pub(crate) fn belongs_to(_: &str, _: &str) -> bool {
        panic!("snapshot boundary is outside the pending/attended guard harness")
    }
}
async fn phone(
    _: axum::extract::State<std::sync::Arc<std::sync::Mutex<state::Hub>>>,
    _: axum::http::Uri,
    _: axum::Json<serde_json::Value>,
) -> Result<axum::Json<serde_json::Value>, axum::http::StatusCode> {
    panic!("pairing HTTP boundary is outside the pending/attended guard harness")
}

// The owned-stop fixture installs app_tools: None and an inert thread in the
// actual RUNNING slot. None of these startup-only boundaries may execute.
mod app_tools {
    use std::{path::PathBuf, sync::Arc};
    pub(crate) type FileSnapshotAuthority = dyn Fn(&str, &str, u32) -> bool + Send + Sync;
    pub(crate) type FileSnapshotRetirement = dyn Fn(&str) + Send + Sync;
    pub(crate) type TopicDispatcher = dyn Fn(&str, &serde_json::Value) -> Result<serde_json::Value, String> + Send + Sync;
    pub(crate) struct AppTools {
        pub(crate) snapshot_authority: Option<Arc<FileSnapshotAuthority>>,
        pub(crate) snapshot_retirement: Option<Arc<FileSnapshotRetirement>>,
    }
    impl AppTools {
        pub(crate) fn open(_: PathBuf, _: Option<Arc<TopicDispatcher>>) -> Option<Self> {
            panic!("app-tool startup is outside the owned-stop harness")
        }
        pub(crate) fn prepare_storage(&self) {
            panic!("app-tool storage is outside the owned-stop harness")
        }
    }
    pub(crate) fn with_exclusive_tool_data(_: impl FnOnce()) {
        panic!("app-tool admission is outside the owned-stop harness")
    }
}
mod pending_oauth_listener {
    use std::sync::Arc;
    use crate::{app_tools::AppTools, pending_oauth::{PendingConfig, PendingOAuthGate}};
    pub(crate) fn listener_gate(_: PendingConfig, _: String, _: u16, _: u16,
        _: Option<Arc<AppTools>>) -> anyhow::Result<Arc<PendingOAuthGate>> {
        panic!("listener startup is outside the owned-stop harness")
    }
    pub(crate) async fn serve(_: Arc<PendingOAuthGate>, _: tokio::net::TcpListener,
        _: tokio::net::TcpListener, _: String) -> std::io::Result<()> {
        panic!("listener serving is outside the owned-stop harness")
    }
}
async fn serve_with_app_tools_and_auth(_: tokio::net::TcpListener, _: tokio::net::TcpListener,
    _: String, _: String, _: Option<std::sync::Arc<app_tools::AppTools>>,
    _: Option<std::sync::Arc<oauth::OAuthState>>) -> std::io::Result<()> {
    panic!("legacy listener serving is outside the owned-stop harness")
}
