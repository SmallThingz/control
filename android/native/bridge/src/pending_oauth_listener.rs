//! Production listener wiring; the gate itself has no dependency on app-tool transports.
use crate::{pending_oauth::{PendingConfig, PendingOAuthGate, Authority, unavailable}, state::Hub};
use axum::{Router, extract::State, middleware, response::{IntoResponse, Response}};
use std::sync::{Arc, Mutex};

/// Construct the service only inside the listener's Tokio runtime. Pending HTTP
/// never reaches this service; existing static/named startup remains separate.
pub(crate) fn listener_gate(config: PendingConfig, key: String, mcp: u16, pair: u16,
    app_tools: Option<Arc<crate::app_tools::AppTools>>) -> anyhow::Result<Arc<PendingOAuthGate>> {
    let hub = Arc::new(Mutex::new(Hub::default()));
    PendingOAuthGate::new(config, key, mcp, pair, hub.clone(), move |authority| {
        crate::mcp_router(move || Ok(crate::tools::Phone::new_gated(
            hub.clone(), app_tools.clone(), authority.clone(),
        )))
    })
}

pub(crate) async fn serve(gate: Arc<PendingOAuthGate>, mcp: tokio::net::TcpListener,
    pair: tokio::net::TcpListener, pair_key: String) -> std::io::Result<()> {
    let phone = owned_phone_router(gate.authority.clone(), pair_key);
    tokio::select! {
        result = axum::serve(mcp, gate.public_router()).into_future() => result,
        result = axum::serve(pair, phone).into_future() => result,
    }
}

pub(crate) fn owned_phone_router(authority: Arc<Authority>, pair_key: String) -> Router {
    use axum::{extract::DefaultBodyLimit, routing::post};
    let mut phone = Router::new();
    for path in crate::PHONE_PATHS {
        phone = phone.route(&format!("/phone/{path}"), post(owned_phone));
    }
    phone.with_state(authority)
        .layer(DefaultBodyLimit::max(32 * 1024))
        .layer(middleware::from_fn_with_state(Arc::new(format!("Bearer {pair_key}")), crate::bearer))
}

async fn owned_phone(State(authority): State<Arc<Authority>>, uri: axum::http::Uri,
    axum::Json(value): axum::Json<serde_json::Value>) -> Response {
    if uri.path() == "/phone/wait" {
        let mut request = {
            let Some(_admission) = authority.enter() else { return unavailable(); };
            match crate::begin_phone_wait(&authority.hub, value) {
                Ok(request) => request,
                Err(status) => return status.into_response(),
            }
        };
        // Never keep the commit guard across an advisory wait; the original
        // authority can retire its Hub and wake this request immediately.
        request.wait().await;
        let Some(_admission) = authority.enter() else { return unavailable(); };
        return crate::finish_phone_wait(&authority.hub, request).into_response();
    }
    let Some(_admission) = authority.enter() else { return unavailable(); };
    crate::phone_request(authority.hub.clone(), uri, value).into_response()
}
