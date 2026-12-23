//! An owned, closed-by-default public listener. No pending state is a static-auth mode.
use crate::{oauth::{OAuthConfig, OAuthState}, state::Hub};
use axum::{Router, extract::{Request, State}, http::{StatusCode, header},
    middleware::{self, Next}, response::{IntoResponse, Response}, routing::any};
use serde::{Deserialize, Serialize};
use std::{path::PathBuf, sync::{Arc, Mutex, MutexGuard, Weak, atomic::{AtomicBool, AtomicU64, Ordering}}};
use tokio::sync::watch;
use tower::ServiceExt;

static NEXT_GENERATION: AtomicU64 = AtomicU64::new(1);

#[derive(Clone, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub(crate) struct PendingConfig {
    pub owner_key_file: PathBuf,
    pub token_state_file: PathBuf,
    pub token_generation: String,
}

#[derive(Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub(crate) struct Lease {
    pub native_lease: String,
    pub generation: i64,
    pub mcp_port: u16,
    pub pair_port: u16,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
#[repr(i32)]
pub(crate) enum Activation {
    Ready = 0,
    Stale = 1,
    AlreadyUsed = 2,
    InvalidOrigin = 3,
    PrepareFailed = 4,
}

/// Shared by public router clones, OAuth commits, the phone session and MCP methods.
/// Publish revocation before waiting for any previously admitted synchronous work.
pub(crate) struct Authority {
    pub token_generation: String,
    alive: AtomicBool,
    commit: Mutex<()>,
    closed: watch::Sender<bool>,
    pub hub: Arc<Mutex<Hub>>,
}
impl Authority {
    fn new(hub: Arc<Mutex<Hub>>, token_generation: String) -> Arc<Self> {
        let (closed, _) = watch::channel(false);
        Arc::new(Self { token_generation, alive: AtomicBool::new(true), commit: Mutex::new(()), closed, hub })
    }
    pub fn is_alive(&self) -> bool { self.alive.load(Ordering::Acquire) }
    pub fn enter(&self) -> Option<MutexGuard<'_, ()>> {
        let guard = self.commit.lock().ok()?;
        self.is_alive().then_some(guard)
    }
    fn close(&self) {
        self.alive.store(false, Ordering::Release);
        self.closed.send_replace(true);
        let _commit = self.commit.lock().unwrap();
        self.hub.lock().unwrap().disconnect();
    }
    pub fn session(&self) -> Option<String> {
        if !self.is_alive() { return None; }
        let mut hub = self.hub.lock().ok()?;
        if !self.is_alive() { return None; }
        hub.sweep();
        hub.app_tool_session().map(str::to_owned)
    }
}


enum Phase {
    Pending,
    Preparing,
    Ready { oauth: Arc<OAuthState>, router: Router },
    Closed,
}
struct StateData {
    phase: Phase,
    preparing: bool,
}
pub(crate) struct PendingOAuthGate {
    lease: Lease,
    config: PendingConfig,
    origin_key: String,
    base: Router,
    pub authority: Arc<Authority>,
    state: Mutex<StateData>,
    prepared: std::sync::Condvar,
}

pub(crate) fn unavailable() -> Response {
    (StatusCode::SERVICE_UNAVAILABLE, [(header::CACHE_CONTROL, "no-store")], "OAuth listener unavailable").into_response()
}

impl PendingOAuthGate {
    pub fn new(config: PendingConfig, origin_key: String, mcp_port: u16, pair_port: u16,
        hub: Arc<Mutex<Hub>>, make_base: impl FnOnce(Arc<Authority>) -> Router) -> anyhow::Result<Arc<Self>> {
        if !crate::valid_token(&origin_key) || !config.owner_key_file.is_absolute()
            || !config.token_state_file.is_absolute() || config.token_generation.len() != 36
            || !config.token_generation.bytes().enumerate().all(|(i, b)| {
                if [8, 13, 18, 23].contains(&i) { b == b'-' } else { b.is_ascii_digit() || (b'a'..=b'f').contains(&b) }
            })
            || config.owner_key_file.parent() != config.token_state_file.parent()
            || config.owner_key_file.parent().and_then(|p| p.file_name()).and_then(|p| p.to_str()) != Some(config.token_generation.as_str())
        { anyhow::bail!("Invalid pending OAuth configuration"); }
        crate::oauth::validate_pending_owner(&config.owner_key_file)?;
        let generation = NEXT_GENERATION.fetch_update(Ordering::AcqRel, Ordering::Acquire,
            |v| (v < i64::MAX as u64).then_some(v + 1)).map_err(|_| anyhow::anyhow!("Listener generation exhausted"))?;
        let authority = Authority::new(hub, config.token_generation.clone());
        let base = make_base(authority.clone());
        Ok(Arc::new(Self {
            lease: Lease { native_lease: format!("{}{}", crate::state::random_id(), crate::state::random_id()),
                generation: generation as i64, mcp_port, pair_port },
            config, origin_key, base, authority,
            state: Mutex::new(StateData { phase: Phase::Pending, preparing: false }),
            prepared: std::sync::Condvar::new(),
        }))
    }
    pub fn lease(&self) -> Lease { self.lease.clone() }
    pub fn matches(&self, lease: &str, generation: i64) -> bool {
        self.lease.native_lease == lease && self.lease.generation == generation
    }
    pub fn public_router(self: &Arc<Self>) -> Router {
        Router::new().fallback(any(dispatch)).with_state(self.clone())
    }
    pub fn activate(self: &Arc<Self>, lease: &str, generation: i64, origin: &str) -> Activation {
        self.activate_with(lease, generation, origin, |config, key, authority| {
            OAuthState::new_attended(config, key, authority)
        })
    }
    fn activate_with(self: &Arc<Self>, lease: &str, generation: i64, origin: &str,
        prepare: impl FnOnce(OAuthConfig, String, Arc<Authority>) -> anyhow::Result<Arc<OAuthState>>) -> Activation {
        if !self.matches(lease, generation) { return Activation::Stale; }
        {
            let mut state = self.state.lock().unwrap();
            match state.phase {
                Phase::Closed => return Activation::Stale,
                Phase::Pending => { state.phase = Phase::Preparing; state.preparing = true; }
                _ => return Activation::AlreadyUsed,
            }
        }
        let config = OAuthConfig { public_origin: origin.into(), owner_key_file: self.config.owner_key_file.clone(),
            token_state_file: Some(self.config.token_state_file.clone()) };
        let valid = origin.len() <= 2048 && config.validate().is_ok();
        // Filesystem preparation never holds the lifecycle/state mutex. Close can
        // revoke the lease while prepare is running, before a router is published.
        let prepared = valid.then(|| prepare(config, self.origin_key.clone(), self.authority.clone()));
        let mut state = self.state.lock().unwrap();
        state.preparing = false;
        self.prepared.notify_all();
        if matches!(state.phase, Phase::Closed) || !self.authority.is_alive() {
            // Drop any prepared store before releasing the state lock to a stop waiter.
            drop(prepared);
            return Activation::Stale;
        }
        match prepared {
            Some(Ok(oauth)) => {
                let router = crate::authenticated_mcp(self.base.clone(), self.origin_key.clone(), Some(oauth.clone()))
                    .layer(middleware::from_fn_with_state(Arc::downgrade(self), guard_ready));
                state.phase = Phase::Ready { oauth, router };
                Activation::Ready
            }
            failed => {
                state.phase = Phase::Closed;
                drop(state);
                self.authority.close();
                if failed.is_none() { Activation::InvalidOrigin } else { Activation::PrepareFailed }
            }
        }
    }
    pub fn close(&self, lease: &str, generation: i64) -> bool {
        if !self.matches(lease, generation) { return false; }
        {
            let mut state = self.state.lock().unwrap();
            state.phase = Phase::Closed;
        }
        self.authority.close();
        true
    }
    pub fn wait_preparation(&self) {
        let mut state = self.state.lock().unwrap();
        while state.preparing { state = self.prepared.wait(state).unwrap(); }
    }
    pub fn oauth(&self, lease: &str, generation: i64) -> Option<Arc<OAuthState>> {
        if !self.matches(lease, generation) || !self.authority.is_alive() { return None; }
        match &self.state.lock().ok()?.phase {
            Phase::Ready { oauth, .. } => Some(oauth.clone()), _ => None,
        }
    }
    fn ready_router(&self) -> Option<Router> {
        if !self.authority.is_alive() { return None; }
        match &self.state.lock().ok()?.phase {
            Phase::Ready { router, .. } => Some(router.clone()), _ => None,
        }
    }
}

async fn dispatch(State(gate): State<Arc<PendingOAuthGate>>, request: Request) -> Response {
    let Some(router) = gate.ready_router() else { return unavailable(); };
    router.oneshot(request).await.unwrap_or_else(|never| match never {})
}
async fn guard_ready(State(gate): State<Weak<PendingOAuthGate>>, request: Request, next: Next) -> Response {
    let Some(gate) = gate.upgrade() else { return unavailable(); };
    let mut closed = gate.authority.closed.subscribe();
    if *closed.borrow() || gate.ready_router().is_none() { return unavailable(); }
    tokio::select! {
        biased;
        _ = closed.changed() => unavailable(),
        response = next.run(request) => if gate.authority.is_alive() { response } else { unavailable() },
    }
}

#[cfg(test)]
#[path = "pending_oauth_tests.rs"]
pub(crate) mod tests;
