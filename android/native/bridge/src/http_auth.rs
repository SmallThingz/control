//! Shared production authentication composition, also used by the focused gate harness.
use crate::oauth;
use axum::{Router, extract::{Request, State}, http::StatusCode, middleware::{self, Next}, response::{IntoResponse, Response}};
use std::sync::Arc;
use sha2::{Digest, Sha256};
use subtle::ConstantTimeEq;

/// Carried by the authenticated HTTP request, never selected by script arguments.
#[derive(Clone, Copy)]
pub(crate) struct ScriptCredential(pub(crate) [u8; 32]);

impl ScriptCredential {
    pub(crate) fn scope(&self, actor: &str) -> String {
        let mut digest = Sha256::new();
        digest.update(b"control/script-state/v1\0");
        digest.update(self.0);
        digest.update(actor.as_bytes());
        format!("{:x}", digest.finalize())
    }
}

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
    let static_credential = ScriptCredential(Sha256::digest(mcp_token.as_bytes()).into());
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
        None => app.layer(axum::Extension(static_credential)),
    }
}
