//! Advisory per-pairing change stream. It never authenticates or renews a
//! pairing, claims a request, updates route facts, or touches a receipt.
use std::sync::{
    Arc,
    atomic::{AtomicBool, Ordering},
};
use tokio::sync::watch;

// Stage B only: leave one second of the current five-second fact freshness
// budget for the ordinary full-fact request. Stage C separates fact admission
// from idle transport liveness; this is not a permanent heartbeat cadence.
pub(crate) const WAIT_LIMIT: std::time::Duration = crate::state::COMMAND_ADMISSION_FRESHNESS
    .saturating_sub(std::time::Duration::from_secs(1));

pub(crate) struct Wake {
    revision: watch::Sender<u64>,
    waiting: Arc<AtomicBool>,
}

impl Default for Wake {
    fn default() -> Self {
        let (revision, _) = watch::channel(0);
        Self { revision, waiting: Arc::new(AtomicBool::new(false)) }
    }
}

impl Wake {
    pub(crate) fn revision(&self) -> u64 {
        *self.revision.borrow()
    }

    pub(crate) fn changed(&self) {
        // Advisory equality only, not an authority token. A 64-bit wrap
        // would require 2^64 actual changes within one original pairing.
        self.revision.send_modify(|revision| *revision = revision.wrapping_add(1));
    }

    pub(crate) fn owns(&self, waiter: &Waiter) -> bool {
        Arc::ptr_eq(&self.waiting, &waiter.waiting)
    }

    pub(crate) fn subscribe(&self) -> Option<Waiter> {
        // Exactly one live waiter per original owner, including cancellation.
        if self.waiting.compare_exchange(false, true, Ordering::AcqRel, Ordering::Acquire).is_err() {
            return None;
        }
        Some(Waiter { receiver: self.revision.subscribe(), waiting: self.waiting.clone() })
    }
}

pub(crate) struct Waiter {
    receiver: watch::Receiver<u64>,
    waiting: Arc<AtomicBool>,
}

impl Waiter {
    pub(crate) async fn wait(&mut self, expected: u64) {
        // subscribe-before-check, including the gap between the mutex unlock
        // and this first poll. No mutex or sender clone survives the await.
        let unchanged = *self.receiver.borrow_and_update() == expected;
        if unchanged {
            let _ = tokio::time::timeout(WAIT_LIMIT, self.receiver.changed()).await;
        }
    }
}

impl Drop for Waiter {
    fn drop(&mut self) {
        self.waiting.store(false, Ordering::Release);
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[tokio::test(start_paused = true)]
    async fn changes_before_first_wait_are_not_lost_and_timeout_is_bounded() {
        let wake = Wake::default();
        let mut waiter = wake.subscribe().unwrap();
        wake.changed();
        let start = tokio::time::Instant::now();
        waiter.wait(0).await;
        assert_eq!(start.elapsed(), std::time::Duration::ZERO);
        assert_eq!(wake.revision(), 1);
        waiter.wait(1).await;
        assert_eq!(start.elapsed(), std::time::Duration::from_secs(4));
        assert_eq!(wake.revision(), 1);
    }

    #[tokio::test(start_paused = true)]
    async fn cancellation_releases_only_original_waiter_and_owner_drop_wakes() {
        let old = Wake::default();
        let mut waiter = old.subscribe().unwrap();
        assert!(old.subscribe().is_none());
        let mut pending = Box::pin(waiter.wait(0));
        tokio::select! {
            biased;
            _ = &mut pending => panic!("idle waiter resolved unexpectedly"),
            _ = tokio::task::yield_now() => {}
        }
        drop(pending);
        drop(waiter);
        let mut waiter = old.subscribe().unwrap();
        let successor = Wake::default();
        let _successor_waiter = successor.subscribe().unwrap();
        drop(old);
        let start = tokio::time::Instant::now();
        waiter.wait(0).await;
        assert_eq!(start.elapsed(), std::time::Duration::ZERO);
        drop(waiter);
        assert!(successor.subscribe().is_none());
    }
}
