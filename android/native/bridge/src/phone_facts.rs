//! Coalesced original-pairing demand for one actual full fact observation.
//! Does not authenticate, renew a lease, dispatch, or authorize a job.
use std::sync::{
    Arc,
    atomic::{AtomicUsize, Ordering},
};
use tokio::sync::watch;

#[derive(Clone)]
pub(crate) struct Owner(Arc<()>);

pub(crate) struct Demand {
    owner: Owner,
    next: u64,
    pending: Option<Pending>,
}
#[derive(Clone, Copy, PartialEq, Eq)]
enum Observation { Pending, Ready, Unavailable }

struct Pending {
    generation: u64,
    waiters: Arc<AtomicUsize>,
    ready: watch::Sender<Observation>,
    queued: bool,
}
impl Default for Demand {
    fn default() -> Self {
        Self { owner: Owner(Arc::new(())), next: 0, pending: None }
    }
}
impl Pending {
    fn active(&self) -> bool {
        self.queued || self.waiters.load(Ordering::Acquire) != 0
    }
}
impl Demand {
    #[cfg(test)]
    pub(crate) fn waiter_count(&self) -> usize {
        self.pending.as_ref().map_or(0, |p| p.waiters.load(Ordering::Acquire))
    }

    pub(crate) fn queued_pending(&self) -> bool {
        self.pending.as_ref().is_some_and(|p| p.queued)
    }

    pub(crate) fn pending_id(&self) -> Option<u64> {
        self.pending.as_ref().filter(|p| p.active()).map(|p| p.generation)
    }

    fn ensure(&mut self) -> Result<(&mut Pending, bool), &'static str> {
        let created = self.pending_id().is_none();
        if created {
            self.next = self.next.checked_add(1).filter(|n| *n <= i64::MAX as u64)
                .ok_or("Phone fact request generation exhausted")?;
            self.pending = Some(Pending { generation: self.next,
                waiters: Arc::new(AtomicUsize::new(0)),
                ready: watch::channel(Observation::Pending).0, queued: false });
        }
        Ok((self.pending.as_mut().unwrap(), created))
    }

    /// Called under the original Hub lock, before the advisory change is
    /// published. The receiver already exists before the caller can await.
    pub(crate) fn subscribe(&mut self, limit: usize) -> Result<(Wait, bool), &'static str> {
        let owner = self.owner.clone();
        let (p, created) = self.ensure()?;
        if p.waiters.load(Ordering::Acquire) >= limit {
            return Err("Phone fact request capacity reached");
        }
        p.waiters.fetch_add(1, Ordering::AcqRel);
        Ok((Wait { owner, generation: p.generation, waiters: p.waiters.clone(),
            receiver: p.ready.subscribe() }, created))
    }

    /// A queued original job may need discovery observations without an MCP
    /// caller still waiting. It contributes one exact non-waiter demand.
    pub(crate) fn queued(&mut self, needed: bool) -> Result<bool, &'static str> {
        if !needed {
            if let Some(p) = self.pending.as_mut() { p.queued = false; }
            return Ok(false);
        }
        let (p, created) = self.ensure()?;
        p.queued = true;
        Ok(created)
    }

    /// A reply correlated to a retired/no-longer-needed generation cannot
    /// complete a successor. The Hub validates and stores real facts first.
    pub(crate) fn complete(&mut self, generation: u64) -> bool {
        self.complete_observation(generation, Observation::Ready)
    }

    pub(crate) fn unavailable(&mut self, generation: u64) -> bool {
        self.complete_observation(generation, Observation::Unavailable)
    }

    fn complete_observation(&mut self, generation: u64, observation: Observation) -> bool {
        if self.pending_id() != Some(generation) { return false; }
        let p = self.pending.take().unwrap();
        p.ready.send_replace(observation);
        true
    }

    pub(crate) fn owns(&self, waiter: &Wait) -> bool {
        self.owns_token(&waiter.owner)
    }

    pub(crate) fn owns_token(&self, owner: &Owner) -> bool {
        Arc::ptr_eq(&self.owner.0, &owner.0)
    }
}

pub(crate) struct Wait {
    owner: Owner,
    generation: u64,
    waiters: Arc<AtomicUsize>,
    receiver: watch::Receiver<Observation>,
}
impl Wait {
    pub(crate) fn owner(&self) -> Owner { self.owner.clone() }
    pub(crate) fn generation(&self) -> u64 { self.generation }
    pub(crate) fn completed(&self) -> bool { *self.receiver.borrow() != Observation::Pending }
    pub(crate) fn unavailable(&self) -> bool { *self.receiver.borrow() == Observation::Unavailable }
    pub(crate) async fn ready(&mut self) -> bool {
        // Sender closes on exact pending owner retirement; completed=true
        // remains observable even if the sender was removed before first poll.
        if self.completed() { return true; }
        while self.receiver.changed().await.is_ok() {
            if self.completed() { return true; }
        }
        self.completed()
    }
}
impl Drop for Wait {
    fn drop(&mut self) {
        self.waiters.fetch_sub(1, Ordering::AcqRel);
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[tokio::test]
    async fn completion_before_await_is_observed_by_all_original_waiters() {
        let mut d = Demand::default();
        let (mut one, created) = d.subscribe(2).unwrap();
        assert!(created);
        let (mut two, created) = d.subscribe(2).unwrap();
        assert!(!created);
        assert_eq!(one.generation(), two.generation());
        assert!(d.subscribe(2).is_err());
        assert!(d.complete(one.generation()));
        assert!(one.ready().await && two.ready().await);
        assert!(d.owns(&one) && d.owns(&two));
        assert!(d.pending_id().is_none());
        let (next, created) = d.subscribe(2).unwrap();
        assert!(created);
        assert!(!d.complete(one.generation()));
        assert_eq!(d.pending_id(), Some(next.generation()));
    }

    #[tokio::test]
    async fn cancellation_and_queued_ownership_dont_revive_a_retired_generation() {
        let mut d = Demand::default();
        let (one, _) = d.subscribe(2).unwrap();
        let previous = one.generation();
        drop(one);
        assert_eq!(d.pending_id(), None);
        assert!(!d.complete(previous));
        assert!(d.queued(true).unwrap());
        let queued = d.pending_id().unwrap();
        assert_ne!(queued, previous);
        let (mut next, created) = d.subscribe(2).unwrap();
        assert!(!created);
        assert_eq!(next.generation(), queued);
        d.queued(false).unwrap();
        assert!(d.complete(queued));
        assert!(next.ready().await);
    }

    #[tokio::test]
    async fn exact_unavailable_observation_is_terminal_not_success_or_new_owner() {
        let mut d = Demand::default();
        let (mut old, _) = d.subscribe(2).unwrap();
        assert!(d.unavailable(old.generation()));
        assert!(old.ready().await && old.unavailable());
        let (next, _) = d.subscribe(2).unwrap();
        assert!(!d.unavailable(old.generation()));
        assert!(!next.completed());
    }

    #[tokio::test]
    async fn owner_retirement_and_reused_generation_are_distinct() {
        let mut d = Demand::default();
        let (mut old, _) = d.subscribe(2).unwrap();
        let mut successor = Demand::default();
        let (new, _) = successor.subscribe(2).unwrap();
        assert_eq!(old.generation(), new.generation());
        assert!(!successor.owns(&old));
        let old_owner = old.owner();
        assert!(!successor.owns_token(&old_owner));
        drop(d);
        assert!(!old.ready().await);
        assert_eq!(successor.pending_id(), Some(new.generation()));
    }
}
