// SPDX-License-Identifier: MIT
//! Typed native Control mode6/7 client. No subprocess, source path or replay.
use super::*;
use crate::mysync_abi::{self, Cancel, Cancellation, Client, ClientOwner, OK, Slice};
use std::{
    collections::HashSet,
    mem,
    os::fd::AsRawFd,
    ptr::{self, NonNull},
    sync::{Arc, Mutex},
};
enum Roster {}
#[repr(C)]
struct Device {
    id: [u8; 64],
    name: Slice,
    platform: Slice,
    local: u8,
}
#[repr(C)]
struct Receipt {
    offer_id: [u8; 32],
    account: [u8; 64],
    device: [u8; 64],
    size: u64,
    sha256: [u8; 64],
    acknowledged: u64,
    phase: u32,
}
#[repr(C)]
struct Observed {
    kind: u32,
    offer_id: [u8; 32],
    cancellation_requested: u8,
    cancellation_dispatched: u8,
    has_receipt: u8,
    receipt: Receipt,
}
#[repr(C)]
struct Offer {
    id: Slice,
    name: Slice,
    size: u64,
    sha256: Slice,
}
#[link(name = "mysync")]
unsafe extern "C" {
    fn mysync_v1_control_file_roster(
        client: *const Client,
        cancel: *mut Cancel,
        out: *mut *mut Roster,
    ) -> i32;
    fn mysync_v1_control_file_roster_len(roster: *const Roster) -> usize;
    fn mysync_v1_control_file_roster_owner(roster: *const Roster, out: *mut [u8; 64]) -> i32;
    fn mysync_v1_control_file_roster_device(
        roster: *const Roster,
        index: usize,
        out: *mut Device,
    ) -> i32;
    fn mysync_v1_control_file_roster_free(roster: *mut Roster);
    fn mysync_v1_control_file_review(
        client: *const Client,
        cancel: *mut Cancel,
        owner: Slice,
        device: Slice,
        out: *mut [u8; 64],
    ) -> i32;
    fn mysync_v1_control_file_status(
        client: *const Client,
        cancel: *mut Cancel,
        owner: Slice,
        device: Slice,
        offer: Slice,
        out: *mut Observed,
    ) -> i32;
    fn mysync_v1_control_file_start(
        client: *const Client,
        cancel: *mut Cancel,
        owner: Slice,
        device: Slice,
        review: Slice,
        offer: *const Offer,
        fd: i32,
    ) -> i32;
    fn mysync_v1_control_file_cancel(
        client: *const Client,
        cancel: *mut Cancel,
        owner: Slice,
        device: Slice,
        offer: Slice,
    ) -> i32;
}
struct RosterOwner(NonNull<Roster>);
impl Drop for RosterOwner {
    fn drop(&mut self) {
        unsafe { mysync_v1_control_file_roster_free(self.0.as_ptr()) }
    }
}
fn bytes(v: &str) -> Slice {
    Slice::bytes(v.as_bytes())
}
fn hex<const N: usize>(v: [u8; N]) -> Result<String> {
    if !v
        .iter()
        .all(|b| b.is_ascii_digit() || (b'a'..=b'f').contains(b))
    {
        return Err("MySync original transfer identity invalid");
    }
    String::from_utf8(v.to_vec()).map_err(|_| "MySync original transfer identity invalid")
}
unsafe fn roster_text(v: Slice, max: usize) -> Result<String> {
    if v.data.is_null() || v.len == 0 || v.len > max {
        return Err("MySync original device roster invalid");
    }
    let text = std::str::from_utf8(unsafe { std::slice::from_raw_parts(v.data, v.len) })
        .map_err(|_| "MySync original device roster invalid")?;
    if text.chars().any(char::is_control) {
        return Err("MySync original device roster invalid");
    }
    Ok(text.to_owned())
}
fn phase(v: u32) -> Result<Phase> {
    Ok(match v {
        0 => Phase::Prepared,
        1 => Phase::AwaitingAcceptance,
        2 => Phase::Sending,
        3 => Phase::FinishDispatched,
        4 => Phase::ReceiverSavedCleanupPending,
        5 => Phase::Completed,
        6 => Phase::LocalStoppedRemoteUnconfirmed,
        7 => Phase::Unresolved,
        _ => return Err("MySync original receipt phase invalid"),
    })
}
fn observed(v: Observed, original: &SendIntent) -> Result<DirectObservation> {
    let id = hex(v.offer_id)?;
    if id != original.offer_id
        || v.has_receipt > 1
        || v.cancellation_requested > 1
        || v.cancellation_dispatched > 1
    {
        return Err("MySync original transfer observation invalid");
    }
    let receipt = if v.has_receipt == 1 {
        Some(PublicReceipt {
            offer_id: hex(v.receipt.offer_id)?,
            account: hex(v.receipt.account)?,
            device: hex(v.receipt.device)?,
            size: v.receipt.size,
            sha256: hex(v.receipt.sha256)?,
            acknowledged: v.receipt.acknowledged,
            status: phase(v.receipt.phase)?,
        })
    } else {
        None
    };
    let result = match v.kind {
        1 => DirectObservation::Retained {
            offer_id: id,
            cancellation_requested: v.cancellation_requested == 1,
            cancellation_dispatched: v.cancellation_dispatched == 1,
            receipt,
        },
        2 if v.cancellation_requested == 0 && v.cancellation_dispatched == 0 => {
            DirectObservation::Durable(receipt.ok_or("MySync durable receipt missing")?)
        }
        _ => return Err("MySync original transfer observation invalid"),
    };
    result.validate(original, None)?;
    Ok(result)
}
struct Retire(Arc<Cancellation>);
impl Drop for Retire {
    fn drop(&mut self) {
        self.0.retire();
    }
}
/// Normal completion joins the bounded blocking call. Dropping its future
/// retires the exact original socket, not the already admitted actor; worker
/// retains the original client/descriptor until eventual return.
async fn blocking<T: Send + 'static>(
    f: impl FnOnce(&Cancellation) -> Result<T> + Send + 'static,
) -> Result<T> {
    let cancel = Arc::new(Cancellation::default());
    let worker = cancel.clone();
    let _retire = Retire(cancel);
    tokio::task::spawn_blocking(move || f(&worker))
        .await
        .map_err(|_| "MySync original worker unavailable")?
}
struct Owner {
    client: ClientOwner,
    account: String,
    local: String,
    cancel_attempts: Mutex<HashSet<String>>,
}
#[derive(Clone)]
pub(crate) struct NativeDirectTransport(Arc<Owner>);
impl NativeDirectTransport {
    pub async fn open() -> Result<Self> {
        blocking(|cancel| {
            let (client, id) = ClientOwner::open(cancel)?;
            let account = mysync_abi::id(id.account)?;
            let local = mysync_abi::id(id.device)?;
            if !public_id(&account) || !public_id(&local) {
                return Err("MySync original identity invalid");
            }
            Ok(Self(Arc::new(Owner {
                client,
                account,
                local,
                cancel_attempts: Mutex::new(HashSet::new()),
            })))
        })
        .await
    }
    pub(crate) fn same_owner(&self, other: &Self) -> bool {
        Arc::ptr_eq(&self.0, &other.0)
    }
    fn match_selection(owner: &Owner, selected: &OwnerDevice) -> Result<()> {
        selected.validate()?;
        if owner.account != selected.account || owner.local == selected.device {
            return Err("MySync original linked owner changed");
        }
        Ok(())
    }
    fn match_intent(owner: &Owner, i: &SendIntent) -> Result<()> {
        if owner.account != i.account
            || owner.local == i.device
            || !offer_id(&i.offer_id)
            || ![&i.owner, &i.review, &i.account, &i.device, &i.sha256]
                .into_iter()
                .all(|v| public_id(v))
            || !eligible_name(&i.name)
        {
            return Err("MySync original linked transfer changed");
        }
        Ok(())
    }
    pub async fn roster(&self) -> Result<Value> {
        let owner = self.0.clone();
        blocking(move |cancel| {
            let mut p = ptr::null_mut();
            let rc = cancel.call(|c| unsafe {
                mysync_v1_control_file_roster(owner.client.0.as_ptr(), c, &mut p)
            })?;
            let roster = NonNull::new(p).map(RosterOwner);
            if rc != OK {
                return Err("MySync linked roster unavailable");
            }
            let roster = roster.ok_or("MySync linked roster missing")?;
            let mut hash = [0; 64];
            if unsafe { mysync_v1_control_file_roster_owner(roster.0.as_ptr(), &mut hash) } != OK {
                return Err("MySync roster owner invalid");
            }
            let count = unsafe { mysync_v1_control_file_roster_len(roster.0.as_ptr()) };
            if !(1..=256).contains(&count) {
                return Err("MySync linked roster invalid");
            }
            let mut devices = Vec::with_capacity(count);
            let (mut local, mut previous) = (0, None);
            for index in 0..count {
                let mut row: Device = unsafe { mem::zeroed() };
                if unsafe {
                    mysync_v1_control_file_roster_device(roster.0.as_ptr(), index, &mut row)
                } != OK
                {
                    return Err("MySync linked roster invalid");
                }
                let id = hex(row.id)?;
                if row.local > 1
                    || ((row.local == 1) != (id == owner.local))
                    || previous.as_ref().is_some_and(|p: &String| p >= &id)
                {
                    return Err("MySync linked roster invalid");
                }
                if row.local == 1 {
                    local += 1;
                }
                let name = unsafe { roster_text(row.name, 256) }?;
                let platform = unsafe { roster_text(row.platform, 128) }?;
                previous = Some(id.clone());
                devices.push(json!({"id":id,"name":name,"platform":platform,"local":row.local==1}));
            }
            if local != 1 {
                return Err("MySync linked roster invalid");
            }
            Ok(json!({"owner":hex(hash)?,"account":owner.account,"devices":devices}))
        })
        .await
    }
    pub async fn review(&self, selected: &OwnerDevice) -> Result<FileReview> {
        Self::match_selection(&self.0, selected)?;
        let owner = self.0.clone();
        let selected = selected.clone();
        blocking(move |cancel| {
            let mut digest = [0; 64];
            let rc = cancel.call(|c| unsafe {
                mysync_v1_control_file_review(
                    owner.client.0.as_ptr(),
                    c,
                    bytes(&selected.owner),
                    bytes(&selected.device),
                    &mut digest,
                )
            })?;
            if rc != OK {
                return Err("MySync linked review unavailable");
            }
            let review = FileReview {
                owner: selected.owner.clone(),
                account: selected.account.clone(),
                device: selected.device.clone(),
                review: hex(digest)?,
            };
            review.validate(&selected)?;
            Ok(review)
        })
        .await
    }
    fn status_inner(
        owner: &Owner,
        cancel: &Cancellation,
        i: &SendIntent,
    ) -> Result<DirectObservation> {
        Self::match_intent(owner, i)?;
        let mut value: Observed = unsafe { mem::zeroed() };
        let rc = cancel.call(|c| unsafe {
            mysync_v1_control_file_status(
                owner.client.0.as_ptr(),
                c,
                bytes(&i.owner),
                bytes(&i.device),
                bytes(&i.offer_id),
                &mut value,
            )
        })?;
        if rc != OK {
            return Err("MySync original transfer status unresolved");
        }
        observed(value, i)
    }
}
#[async_trait::async_trait]
impl DirectTransport for NativeDirectTransport {
    async fn start(
        &self,
        reserved: ReservedIntent,
        source: OwnedFd,
    ) -> std::result::Result<DirectObservation, StartFailure> {
        let owner = self.0.clone();
        blocking(move |cancel| {
            let result = (|| {
                let i = reserved.original();
                Self::match_intent(&owner, i).map_err(StartFailure::NotAdmitted)?;
                let offer = Offer {
                    id: bytes(&i.offer_id),
                    name: bytes(&i.name),
                    size: i.size,
                    sha256: bytes(&i.sha256),
                };
                let rc = cancel
                    .call(|c| unsafe {
                        mysync_v1_control_file_start(
                            owner.client.0.as_ptr(),
                            c,
                            bytes(&i.owner),
                            bytes(&i.device),
                            bytes(&i.review),
                            &offer,
                            source.as_raw_fd(),
                        )
                    })
                    .map_err(StartFailure::NotAdmitted)?;
                match rc {
                    OK => Self::status_inner(&owner, cancel, i).map_err(StartFailure::Unknown),
                    2 => Err(StartFailure::NotAdmitted(
                        "MySync refused the original reviewed offer",
                    )),
                    4 => Err(StartFailure::NotAdmitted(
                        "Original MySync provider unavailable",
                    )),
                    5 => Err(StartFailure::NotAdmitted(
                        "Original reviewed source descriptor invalid",
                    )),
                    6 => Err(StartFailure::NotAdmitted(
                        "Original request cancelled before admission",
                    )),
                    7 => Err(StartFailure::NotAdmitted("Original MySync account changed")),
                    8 => Err(StartFailure::NotAdmitted("Original MySync provider busy")),
                    _ => Err(StartFailure::Unknown(
                        "MySync original admission unresolved",
                    )),
                }
            })();
            Ok(result)
        })
        .await
        .map_err(StartFailure::Unknown)?
    }
    async fn status(&self, original: &SendIntent) -> Result<DirectObservation> {
        let owner = self.0.clone();
        let i = original.clone();
        blocking(move |cancel| Self::status_inner(&owner, cancel, &i)).await
    }
    async fn cancel(&self, original: &SendIntent) -> Result<DirectObservation> {
        Self::match_intent(&self.0, original)?;
        if !self
            .0
            .cancel_attempts
            .lock()
            .map_err(|_| "MySync original cancel owner unavailable")?
            .insert(original.offer_id.clone())
        {
            return Err("Original cancellation already attempted; observe its receipt");
        }
        let owner = self.0.clone();
        let i = original.clone();
        blocking(move |cancel| {
            let rc = cancel.call(|c| unsafe {
                mysync_v1_control_file_cancel(
                    owner.client.0.as_ptr(),
                    c,
                    bytes(&i.owner),
                    bytes(&i.device),
                    bytes(&i.offer_id),
                )
            })?;
            if rc != OK {
                return Err("MySync original cancellation unresolved");
            }
            Self::status_inner(&owner, cancel, &i)
        })
        .await
    }
}
