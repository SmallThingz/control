// SPDX-License-Identifier: MIT
//! Shared immutable MySync client identity and cancellation ownership for Control.
use std::{
    ptr::{self, NonNull},
    sync::{Arc, Mutex},
};
type Result<T> = std::result::Result<T, &'static str>;
#[repr(C)]
pub(crate) struct Slice {
    pub(crate) data: *const u8,
    pub(crate) len: usize,
}
impl Slice {
    pub(crate) fn bytes(b: &[u8]) -> Self {
        Self {
            data: if b.is_empty() {
                ptr::null()
            } else {
                b.as_ptr()
            },
            len: b.len(),
        }
    }
}
#[repr(C)]
pub(crate) struct Identity {
    pub(crate) account: [u8; 64],
    pub(crate) device: [u8; 64],
}
pub(crate) enum Client {}
pub(crate) enum Cancel {}
#[link(name = "mysync")]
unsafe extern "C" {
    fn mysync_v1_cancel_new() -> *mut Cancel;
    fn mysync_v1_cancel_request(p: *mut Cancel);
    fn mysync_v1_cancel_free(p: *mut Cancel);
    fn mysync_v1_client_open(c: *mut Cancel, out: *mut *mut Client, id: *mut Identity) -> i32;
    fn mysync_v1_client_free(p: *mut Client);
}
pub(crate) const OK: i32 = 0;
pub(crate) const ABSENT: i32 = 1;
pub(crate) const REJECTED: i32 = 2;
struct Token(NonNull<Cancel>);
// The C ABI explicitly permits independent concurrent cancel_request; the
// reference count prevents free until both the active call and cancel join.
unsafe impl Send for Token {}
unsafe impl Sync for Token {}
impl Drop for Token {
    fn drop(&mut self) {
        unsafe { mysync_v1_cancel_free(self.0.as_ptr()) }
    }
}
#[derive(Default)]
struct CancelState {
    retired: bool,
    active: Option<Arc<Token>>,
}
#[derive(Default)]
pub(crate) struct Cancellation(Mutex<CancelState>);
struct Active<'a> {
    owner: &'a Cancellation,
    token: Arc<Token>,
}
impl Drop for Active<'_> {
    fn drop(&mut self) {
        let mut state = self.owner.0.lock().unwrap_or_else(|p| p.into_inner());
        if state
            .active
            .as_ref()
            .is_some_and(|t| Arc::ptr_eq(t, &self.token))
        {
            state.active.take();
        }
    }
}
impl Cancellation {
    pub(crate) fn retire(&self) {
        let token = {
            let mut state = self.0.lock().unwrap_or_else(|p| p.into_inner());
            state.retired = true;
            state.active.clone()
        };
        if let Some(token) = token {
            unsafe { mysync_v1_cancel_request(token.0.as_ptr()) }
        }
    }
    pub(crate) fn is_retired(&self) -> bool {
        self.0.lock().unwrap_or_else(|p| p.into_inner()).retired
    }
    pub(crate) fn call<T>(&self, f: impl FnOnce(*mut Cancel) -> T) -> Result<T> {
        let token = Arc::new(Token(
            NonNull::new(unsafe { mysync_v1_cancel_new() })
                .ok_or("MySync cancellation unavailable")?,
        ));
        {
            let mut state = self.0.lock().unwrap_or_else(|p| p.into_inner());
            if state.retired || state.active.is_some() {
                return Err("MySync original owner unavailable");
            }
            state.active = Some(token.clone());
        }
        let active = Active { owner: self, token };
        Ok(f(active.token.0.as_ptr()))
    }
}
pub(crate) struct ClientOwner(pub(crate) NonNull<Client>);
impl Drop for ClientOwner {
    fn drop(&mut self) {
        unsafe { mysync_v1_client_free(self.0.as_ptr()) }
    }
}
// The C client stores immutable endpoint path, owned generation FD and identity.
// All effects use separate sockets and keep the shared client alive until return.
unsafe impl Send for ClientOwner {}
unsafe impl Sync for ClientOwner {}
impl ClientOwner {
    pub(crate) fn open(cancel: &Cancellation) -> Result<(Self, Identity)> {
        let mut pointer = ptr::null_mut();
        let mut identity = Identity {
            account: [0; 64],
            device: [0; 64],
        };
        let status = cancel
            .call(|token| unsafe { mysync_v1_client_open(token, &mut pointer, &mut identity) })?;
        let client = NonNull::new(pointer).map(Self);
        if status != OK {
            return Err("MySync original account unavailable");
        }
        Ok((client.ok_or("MySync client missing")?, identity))
    }
}
pub(crate) fn id(raw: [u8; 64]) -> Result<String> {
    String::from_utf8(raw.to_vec()).map_err(|_| "MySync owner identity invalid")
}
