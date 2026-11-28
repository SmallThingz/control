//! Production listener wiring; the gate itself has no dependency on app-tool transports.
use crate::{pending_oauth::{PendingConfig, PendingOAuthGate, Authority, unavailable}, state::Hub};
use axum::{Router, extract::State, middleware, response::{IntoResponse, Response}};
use std::sync::{Arc, Mutex};

/// Construct the service only inside the listener's Tokio runtime. Pending HTTP
/// never reaches this service; existing static/named startup remains separate.
pub(crate) fn listener_gate(config: PendingConfig, key: String, mcp: u16, pair: u16,
    app_tools: Option<Arc<crate::app_tools::AppTools>>) -> anyhow::Result<Arc<PendingOAuthGate>> {
    use rmcp::transport::streamable_http_server::{StreamableHttpService, StreamableHttpServerConfig, session::local::LocalSessionManager};
    let hub = Arc::new(Mutex::new(Hub::default()));
    PendingOAuthGate::new(config, key, mcp, pair, hub.clone(), move |authority| {
        let mut config = StreamableHttpServerConfig::default();
        config.json_response = true;
        let service = StreamableHttpService::new(
            move || Ok(crate::tools::Phone::new_gated(hub.clone(), app_tools.clone(), authority.clone())),
            Arc::new(LocalSessionManager::default()), config);
        Router::new().nest_service("/mcp", service)
    })
}

pub(crate) async fn serve(gate: Arc<PendingOAuthGate>, mcp: tokio::net::TcpListener,
    pair: tokio::net::TcpListener, pair_key: String) -> std::io::Result<()> {
    use axum::{extract::DefaultBodyLimit, routing::post};
    let mut phone = Router::new();
    for path in ["session", "targets", "admit_app_control", "revoke_app_control", "suspend_app_control",
        "resume_app_control", "poll", "claim", "result", "disconnect"] {
        phone = phone.route(&format!("/phone/{path}"), post(owned_phone));
    }
    let phone = phone.with_state(gate.authority.clone())
        .layer(DefaultBodyLimit::max(32 * 1024))
        .layer(middleware::from_fn_with_state(Arc::new(format!("Bearer {pair_key}")), crate::bearer));
    tokio::select! {
        result = axum::serve(mcp, gate.public_router()).into_future() => result,
        result = axum::serve(pair, phone).into_future() => result,
    }
}

async fn owned_phone(State(authority): State<Arc<Authority>>, uri: axum::http::Uri,
    axum::Json(value): axum::Json<serde_json::Value>) -> Response {
    let Some(_admission) = authority.enter() else { return unavailable(); };
    crate::phone_request(authority.hub.clone(), uri, value).into_response()
}
