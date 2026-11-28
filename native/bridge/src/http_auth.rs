//! Shared production authentication composition, also used by the focused gate harness.
use crate::oauth;
use axum::{Router, extract::{Request, State}, http::StatusCode, middleware::{self, Next}, response::{IntoResponse, Response}};
use std::sync::Arc;
use subtle::ConstantTimeEq;

pub(crate) async fn bearer(State(expected): State<Arc<String>>, req: Request, next: Next) -> Response {
    let matches = req
        .headers()
        .get("authorization")
        .is_some_and(|h| bool::from(h.as_bytes().ct_eq(expected.as_bytes())));
    if !matches {
        return StatusCode::UNAUTHORIZED.into_response();
    }
    next.run(req).await
}
pub(crate) fn authenticated_mcp(
    app: Router,
    mcp_token: String,
    oauth: Option<Arc<oauth::OAuthState>>,
) -> Router {
    let app = app.layer(middleware::from_fn_with_state(
        Arc::new(format!("Bearer {mcp_token}")),
        bearer,
    ));
    match oauth {
        Some(state) => app
            // OAuth validates the external bearer before supplying the internal key.
            // No static-key fallback exists in this mode, including on loopback.
            .layer(middleware::from_fn_with_state(
                state.clone(),
                oauth::authenticate,
            ))
            .merge(state.routes()),
        None => app,
    }
}
