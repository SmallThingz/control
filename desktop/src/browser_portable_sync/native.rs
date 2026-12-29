// SPDX-License-Identifier: MIT
//! Exact MySync mode-5 shared C ABI adapter; no subprocess or path fallback.
use crate::portable_direct::{Bound, CHUNK, Lease, Transport, Written};
use std::{
    ptr::{self, NonNull},
    sync::Arc,
};
type Result<T> = std::result::Result<T, &'static str>;
pub(crate) use crate::mysync_abi::Cancellation;
use crate::mysync_abi::{ABSENT, Cancel, Client, ClientOwner, OK, REJECTED, Slice, id};
enum Roster {}
enum Buffer {}
enum Handle {}
#[link(name = "mysync")]
unsafe extern "C" {
    fn mysync_v1_control_portable_open(
        p: *const Client,
        c: *mut Cancel,
        expected: Slice,
        out: *mut *mut Handle,
        roster: *mut *mut Roster,
    ) -> i32;
    fn mysync_v1_control_portable_read(
        p: *const Handle,
        c: *mut Cancel,
        key: Slice,
        out: *mut *mut Buffer,
    ) -> i32;
    fn mysync_v1_control_portable_write(
        p: *const Handle,
        c: *mut Cancel,
        key: Slice,
        value: Slice,
    ) -> i32;
    fn mysync_v1_control_portable_close(p: *const Handle, c: *mut Cancel) -> i32;
    fn mysync_v1_control_portable_free(p: *mut Handle);
    fn mysync_v1_roster_len(p: *const Roster) -> usize;
    fn mysync_v1_roster_id(p: *const Roster, i: usize, out: *mut u8) -> i32;
    fn mysync_v1_roster_free(p: *mut Roster);
    fn mysync_v1_buffer_data(p: *const Buffer) -> *const u8;
    fn mysync_v1_buffer_len(p: *const Buffer) -> usize;
    fn mysync_v1_buffer_free(p: *mut Buffer);
}
struct RosterOwner(NonNull<Roster>);
impl Drop for RosterOwner {
    fn drop(&mut self) {
        unsafe { mysync_v1_roster_free(self.0.as_ptr()) }
    }
}
struct BufferOwner(NonNull<Buffer>);
impl Drop for BufferOwner {
    fn drop(&mut self) {
        unsafe { mysync_v1_buffer_free(self.0.as_ptr()) }
    }
}
pub(crate) struct NativeTransport(pub Arc<Cancellation>);
pub(crate) struct NativeLease {
    handle: NonNull<Handle>,
    cancel: Arc<Cancellation>,
}
impl Drop for NativeLease {
    fn drop(&mut self) {
        unsafe { mysync_v1_control_portable_free(self.handle.as_ptr()) }
    }
}
impl Transport for NativeTransport {
    type Lease = NativeLease;
    fn bind(&mut self, expected: Option<&str>) -> Result<(NativeLease, Bound)> {
        let (client, identity) = ClientOwner::open(&self.0)?;
        let mut handle = ptr::null_mut();
        let mut roster = ptr::null_mut();
        let status = self.0.call(|c| unsafe {
            mysync_v1_control_portable_open(
                client.0.as_ptr(),
                c,
                Slice::bytes(expected.unwrap_or("").as_bytes()),
                &mut handle,
                &mut roster,
            )
        })?;
        let lease = NonNull::new(handle).map(|handle| NativeLease {
            handle,
            cancel: self.0.clone(),
        });
        let roster = NonNull::new(roster).map(RosterOwner);
        if status != OK {
            return Err("MySync original portable account unavailable");
        }
        let lease = lease.ok_or("MySync retained owner missing")?;
        let roster = roster.ok_or("MySync active device roster missing")?;
        let count = unsafe { mysync_v1_roster_len(roster.0.as_ptr()) };
        if !(1..=128).contains(&count) {
            return Err("MySync roster invalid");
        }
        let mut active_devices = Vec::with_capacity(count);
        for n in 0..count {
            let mut raw = [0; 64];
            if unsafe { mysync_v1_roster_id(roster.0.as_ptr(), n, raw.as_mut_ptr()) } != OK {
                return Err("MySync roster invalid");
            }
            active_devices.push(id(raw)?);
        }
        Ok((
            lease,
            Bound {
                account: id(identity.account)?,
                local_device: id(identity.device)?,
                active_devices,
            },
        ))
    }
}
impl Lease for NativeLease {
    fn read(&mut self, key: &str) -> Result<Option<Vec<u8>>> {
        let mut out = ptr::null_mut();
        let status = self.cancel.call(|c| unsafe {
            mysync_v1_control_portable_read(
                self.handle.as_ptr(),
                c,
                Slice::bytes(key.as_bytes()),
                &mut out,
            )
        })?;
        let out = NonNull::new(out).map(BufferOwner);
        if status == ABSENT && out.is_none() {
            return Ok(None);
        }
        if status != OK {
            return Err("MySync original read unavailable");
        }
        let out = out.ok_or("MySync read receipt missing")?;
        let n = unsafe { mysync_v1_buffer_len(out.0.as_ptr()) };
        if n > CHUNK {
            return Err("MySync portable chunk exceeds bound");
        }
        if n == 0 {
            return Ok(Some(Vec::new()));
        }
        let p = unsafe { mysync_v1_buffer_data(out.0.as_ptr()) };
        if p.is_null() {
            return Err("MySync read receipt invalid");
        }
        Ok(Some(unsafe { std::slice::from_raw_parts(p, n) }.to_vec()))
    }
    fn write(&mut self, key: &str, bytes: &[u8]) -> Result<Written> {
        let status = self.cancel.call(|c| unsafe {
            mysync_v1_control_portable_write(
                self.handle.as_ptr(),
                c,
                Slice::bytes(key.as_bytes()),
                Slice::bytes(bytes),
            )
        })?;
        Ok(match status {
            OK => Written::Applied,
            REJECTED => Written::Rejected,
            _ => Written::Unknown,
        })
    }
    fn close(self) -> Result<()> {
        let status = self
            .cancel
            .call(|c| unsafe { mysync_v1_control_portable_close(self.handle.as_ptr(), c) })?;
        if status == OK {
            Ok(())
        } else {
            Err("MySync original owner close unavailable")
        }
    }
}
