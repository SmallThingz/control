// SPDX-License-Identifier: MIT
//! Private direct-transport contract for Control's portable settings/scripts.
//! This module has no CLI, guessed native symbols or wire implementation.
//! The future admitted MySync library adapter supplies the retained lease.
//! Run all methods on that owner's dedicated blocking worker, never the UI.

pub(crate) const CHUNK: usize = 49_152;
const MAX_ROSTER: usize = 128;
type Result<T> = std::result::Result<T, &'static str>;

fn hex_id(id: &str) -> bool {
    id.len() == 64 && id.bytes().all(|b| b.is_ascii_digit() || (b'a'..=b'f').contains(&b))
}
#[derive(Clone, Debug, PartialEq, Eq)]
pub(crate) struct Bound {
    pub account: String,
    pub local_device: String,
    pub active_devices: Vec<String>,
}
impl Bound {
    fn validate(&self, expected: Option<&str>) -> Result<()> {
        if !hex_id(&self.account) || !hex_id(&self.local_device)
            || expected.is_some_and(|id| id != self.account)
            || self.active_devices.is_empty() || self.active_devices.len() > MAX_ROSTER
            || self.active_devices.iter().any(|id| !hex_id(id))
            || self.active_devices.windows(2).any(|ids| ids[0] >= ids[1])
            || self.active_devices.binary_search(&self.local_device).is_err() {
            return Err("MySync portable owner changed");
        }
        Ok(())
    }
}
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub(crate) enum Written { Applied, Rejected, Unknown }

/// An exact original provider mode-5 lease with typed operations. Its Drop
/// must retire only this native connection, never a subsequent owner.
/// The adapter owns an explicit cancellation token/worker join for in-flight
/// calls; no process identity, caller app ID, resource selector or retry here.
pub(crate) trait Lease {
    fn read(&mut self, key: &str) -> Result<Option<Vec<u8>>>;
    fn write(&mut self, key: &str, bytes: &[u8]) -> Result<Written>;
    fn close(self) -> Result<()>;
}
pub(crate) trait Transport {
    type Lease: Lease;
    fn bind(&mut self, expected_account: Option<&str>) -> Result<(Self::Lease, Bound)>;
}
pub(crate) struct Session<T: Transport> {
    transport: T,
    lease: Option<T::Lease>,
}
impl<T: Transport> Session<T> {
    pub fn new(transport: T) -> Self { Self { transport, lease: None } }
    pub fn bind(&mut self, expected: Option<&str>) -> Result<Bound> {
        if self.lease.is_some() || expected.is_some_and(|id| !hex_id(id)) {
            return Err("Invalid MySync portable owner");
        }
        let (lease, bound) = self.transport.bind(expected)?;
        bound.validate(expected)?; // invalid binding drops the exact original lease
        self.lease = Some(lease);
        Ok(bound)
    }
    pub fn read(&mut self, key: &str) -> Result<Option<Vec<u8>>> {
        let result = self.lease.as_mut().ok_or("MySync portable session not bound")?.read(key);
        match result {
            Ok(value) if value.as_ref().is_none_or(|bytes| bytes.len() <= CHUNK) => Ok(value),
            _ => { self.lease.take(); Err("MySync portable owner or read unavailable") }
        }
    }
    pub fn write(&mut self, key: &str, bytes: &[u8]) -> Result<Written> {
        if bytes.len() > CHUNK { return Err("MySync portable chunk exceeds bound"); }
        let result = self.lease.as_mut().ok_or("MySync portable session not bound")?.write(key, bytes);
        match result {
            Ok(Written::Applied) => Ok(Written::Applied),
            Ok(Written::Rejected) => { self.lease.take(); Ok(Written::Rejected) }
            // Once admitted, an unavailable or malformed response is not
            // permission to replay. Retire this exact lease; explicit rebind
            // and fresh user-visible reconciliation belongs to the caller.
            Ok(Written::Unknown) | Err(_) => { self.lease.take(); Ok(Written::Unknown) }
        }
    }
    pub fn close(&mut self) -> Result<()> {
        self.lease.take().ok_or("MySync portable session not bound")?.close()
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::{cell::RefCell, collections::VecDeque, rc::Rc};
    #[derive(Default)] struct State {
        binds:usize, drops:usize, closes:usize, writes:usize,
        reads:VecDeque<Result<Option<Vec<u8>>>>, replies:VecDeque<Result<Written>>,
    }
    struct MockTransport { state:Rc<RefCell<State>>, bound:Bound }
    struct MockLease(Rc<RefCell<State>>);
    impl Drop for MockLease { fn drop(&mut self){self.0.borrow_mut().drops+=1;} }
    impl Lease for MockLease {
        fn read(&mut self,_:&str)->Result<Option<Vec<u8>>>{self.0.borrow_mut().reads.pop_front().unwrap()}
        fn write(&mut self,_:&str,_:&[u8])->Result<Written>{let mut s=self.0.borrow_mut();s.writes+=1;s.replies.pop_front().unwrap()}
        fn close(self)->Result<()>{self.0.borrow_mut().closes+=1;Ok(())}
    }
    impl Transport for MockTransport {
        type Lease=MockLease;
        fn bind(&mut self,_:Option<&str>)->Result<(MockLease,Bound)>{self.state.borrow_mut().binds+=1;Ok((MockLease(self.state.clone()),self.bound.clone()))}
    }
    fn setup(bound:Bound)->(Session<MockTransport>,Rc<RefCell<State>>){
        let state=Rc::new(RefCell::new(State::default())); (Session::new(MockTransport{state:state.clone(),bound}),state)
    }
    fn good()->Bound {Bound{account:"a".repeat(64),local_device:"b".repeat(64),active_devices:vec!["b".repeat(64),"c".repeat(64)]}}
    #[test] fn binding_preserves_expected_account_and_original_lease() {
        let(mut s,state)=setup(good());assert!(s.bind(Some(&"d".repeat(64))).is_err());assert_eq!(state.borrow().drops,1);
        assert_eq!(s.bind(Some(&"a".repeat(64))).unwrap(),good());assert!(s.bind(None).is_err());assert_eq!(state.borrow().binds,2);
        s.close().unwrap();assert_eq!((state.borrow().closes,state.borrow().drops),(1,2));assert!(s.close().is_err());
    }
    #[test] fn invalid_roster_retires_without_leaking_owner() {
        for ids in [vec!["c".repeat(64)],vec!["b".repeat(64),"b".repeat(64)],vec!["c".repeat(64),"b".repeat(64)]] {
            let mut bad=good();bad.active_devices=ids;let(mut s,state)=setup(bad);assert!(s.bind(None).is_err());assert_eq!(state.borrow().drops,1);
        }
    }
    #[test] fn absent_empty_and_oversize_read_are_distinct() {
        let(mut s,state)=setup(good());s.bind(None).unwrap();state.borrow_mut().reads.extend([Ok(None),Ok(Some(vec![])),Ok(Some(vec![0;CHUNK+1]))]);
        assert_eq!(s.read("key").unwrap(),None);assert_eq!(s.read("key").unwrap(),Some(vec![]));assert!(s.read("key").is_err());assert!(s.read("key").is_err());assert_eq!(state.borrow().drops,1);
    }
    #[test] fn rejection_or_uncertainty_never_replays_and_retires_only_original() {
        for(rejected,expected) in [(Ok(Written::Rejected),Written::Rejected),(Ok(Written::Unknown),Written::Unknown),(Err("lost response"),Written::Unknown)] {
            let(mut s,state)=setup(good());s.bind(None).unwrap();state.borrow_mut().replies.extend([Ok(Written::Applied),rejected]);
            assert!(s.write("key",&vec![0;CHUNK+1]).is_err());assert_eq!(state.borrow().writes,0);
            assert_eq!(s.write("key",b"first").unwrap(),Written::Applied);assert_eq!(s.write("key",b"original").unwrap(),expected);
            assert!(s.write("key",b"original").is_err());assert_eq!((state.borrow().writes,state.borrow().drops),(2,1));
            s.bind(None).unwrap();drop(s);assert_eq!(state.borrow().drops,2);
        }
    }
}
