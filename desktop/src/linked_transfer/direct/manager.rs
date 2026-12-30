// SPDX-License-Identifier: MIT
//! Actual Control Exchange original actor manager. No process owner, helper,
//! re-opened source, generic request or replay. The existing durable intent
//! store remains the only local write barrier.
use super::*;
use std::{
    collections::{HashMap, VecDeque},
    sync::{Arc, Mutex},
};
use tokio::sync::Mutex as AsyncMutex;

#[derive(Clone)]
struct RosterLease {
    sequence: u64,
    owner: String,
    account: String,
    transport: NativeDirectTransport,
}
#[derive(Clone)]
struct ReviewLease {
    conversation: String,
    review: ReviewedOffer,
    transport: NativeDirectTransport,
}
struct Active {
    conversation: String,
    intent: SendIntent,
    transport: NativeDirectTransport,
    observation: Arc<AsyncMutex<Option<DirectObservation>>>,
    history_limit: usize,
}
#[derive(Default)]
struct State {
    sequence: u64,
    roster_sequence: HashMap<String, u64>,
    rosters: HashMap<String, RosterLease>,
    reviews: HashMap<String, ReviewLease>,
    active: HashMap<String, Arc<Active>>,
    history: VecDeque<(String, DirectObservation)>,
}
#[derive(Default, Clone)]
pub(crate) struct NativeTransferManager(Arc<Mutex<State>>);
struct PendingRoster<'a> {
    manager: &'a NativeTransferManager,
    conversation: &'a str,
    sequence: u64,
}
impl Drop for PendingRoster<'_> {
    fn drop(&mut self) {
        if let Ok(mut state)=self.manager.state() {
            if state.roster_sequence.get(self.conversation)==Some(&self.sequence) {
                state.roster_sequence.remove(self.conversation);
            }
        }
    }
}
impl NativeTransferManager {
    fn state(&self) -> Result<std::sync::MutexGuard<'_, State>> {
        self.0
            .lock()
            .map_err(|_| "Original transfer state unavailable")
    }
    pub async fn direct_roster(&self, conversation: &str) -> Result<Value> {
        if !public_id(conversation) {
            return Err("Original transfer conversation unavailable");
        }
        NativeDirectTransport::open().await?.roster().await
    }

    pub async fn roster(&self, conversation: &str) -> Result<Value> {
        if !public_id(conversation) {
            return Err("Original transfer conversation unavailable");
        }
        let seq = {
            let mut state = self.state()?;
            state.sequence = state
                .sequence
                .checked_add(1)
                .ok_or("Roster review generation exhausted")?;
            let seq = state.sequence;
            state.roster_sequence.insert(conversation.to_owned(), seq);
            // No stale roster may acquire another reviewed original while a
            // replacement request is unresolved. Existing reviews keep their
            // own actual client generation, not the mutable current roster.
            state.rosters.remove(conversation);
            seq
        };
        let _pending=PendingRoster{manager:self,conversation,sequence:seq};
        let transport = NativeDirectTransport::open().await?;
        let roster = transport.roster().await?;
        let owner = roster["owner"]
            .as_str()
            .filter(|v| public_id(v))
            .ok_or("Original roster owner invalid")?
            .to_owned();
        let account = roster["account"]
            .as_str()
            .filter(|v| public_id(v))
            .ok_or("Original roster account invalid")?
            .to_owned();
        let mut state = self.state()?;
        if state.roster_sequence.get(conversation) != Some(&seq) {
            return Err("Original roster review replaced");
        }
        state.roster_sequence.remove(conversation);
        // A different actual owner/account revision cannot admit an old
        // unsubmitted review. Active/durable originals are separate and
        // never retired by a roster refresh.
        state.reviews.retain(|_, lease| lease.conversation != conversation ||
            (lease.review.selection.owner == owner && lease.review.selection.account == account));
        state.rosters.insert(
            conversation.to_owned(),
            RosterLease {
                sequence: seq,
                owner,
                account,
                transport,
            },
        );
        Ok(roster)
    }
    pub async fn review(
        &self,
        conversation: &str,
        selected: &OwnerDevice,
    ) -> Result<ReviewedOffer> {
        selected.validate()?;
        let original = self
            .state()?
            .rosters
            .get(conversation)
            .filter(|lease| lease.owner == selected.owner && lease.account == selected.account)
            .cloned()
            .ok_or("Original linked roster changed; review the current roster")?;
        let review = ReviewedOffer::new(original.transport.review(selected).await?)?;
        review.selection.validate(selected)?;
        let mut state = self.state()?;
        if !state.rosters.get(conversation).is_some_and(|lease| {
            lease.sequence == original.sequence && lease.transport.same_owner(&original.transport)
        }) {
            return Err("Original linked roster changed; review again");
        }
        if state.reviews.contains_key(&review.offer_id) {
            return Err("Original reviewed offer identity unavailable");
        }
        state.reviews.insert(
            review.offer_id.clone(),
            ReviewLease {
                conversation: conversation.to_owned(),
                review: review.clone(),
                transport: original.transport,
            },
        );
        Ok(review)
    }
    fn active(
        &self,
        id: &str,
        conversation: &str,
        selected: &OwnerDevice,
    ) -> Result<Option<Arc<Active>>> {
        selected.validate()?;
        if !offer_id(id) || !public_id(conversation) {
            return Err("Original transfer owner unavailable");
        }
        let actor = self.state()?.active.get(id).cloned();
        if let Some(a) = actor.as_ref() {
            if a.conversation != conversation
                || a.intent.owner != selected.owner
                || a.intent.account != selected.account
                || a.intent.device != selected.device
            {
                return Err("Original linked transfer owner changed");
            }
        }
        Ok(actor)
    }
    fn finish(&self, actor: &Arc<Active>, durable: Option<&DirectObservation>) -> Result<()> {
        let mut state = self.state()?;
        if state
            .active
            .get(&actor.intent.offer_id)
            .is_some_and(|a| Arc::ptr_eq(a, actor))
        {
            if let Some(observation) = durable {
                if !matches!(observation, DirectObservation::Durable(_)) {
                    return Err("Original retirement not established");
                }
                state.history.retain(|(id, _)| id != &actor.intent.offer_id);
                while state.history.len() >= actor.history_limit {
                    state.history.pop_front();
                }
                state
                    .history
                    .push_back((actor.intent.offer_id.clone(), observation.clone()));
            }
            state.active.remove(&actor.intent.offer_id);
        }
        Ok(())
    }
    pub async fn send(
        &self,
        store: &IntentStore,
        conversation: &str,
        selected: &OwnerDevice,
        review: &ReviewedOffer,
        source: LinkedTransferSource,
        max_active: usize,
        max_active_bytes: u64,
    ) -> Result<Submission> {
        self.send_with_transport(store,conversation,selected,review,source,None,max_active,max_active_bytes).await
    }

    /// The caller already knows the correlation ID before any submission.
    /// The provider internally verifies the exact current roster owner and
    /// authenticated linked device. No separate UI/tool review or grant.
    pub async fn send_direct(
        &self,
        store: &IntentStore,
        conversation: &str,
        selected: &OwnerDevice,
        id: &str,
        source: LinkedTransferSource,
        cancellation: &tokio_util::sync::CancellationToken,
        max_active: usize,
        max_active_bytes: u64,
    ) -> Result<Submission> {
        if !public_id(conversation) || !offer_id(id) || max_active == 0 {
            return Err("Original transfer identity unavailable");
        }
        selected.validate()?;
        if cancellation.is_cancelled() { return Err("Linked transfer request cancelled before submission"); }
        // A new actual native client, not a cached roster or old token. The
        // service recomputes the owner digest including peer incarnation.
        let transport=NativeDirectTransport::open().await?;
        if cancellation.is_cancelled() { return Err("Linked transfer request cancelled before submission"); }
        let selection=transport.review(selected).await?;
        selection.validate(selected)?;
        if cancellation.is_cancelled() { return Err("Linked transfer request cancelled before submission"); }
        let review=ReviewedOffer{offer_id:id.to_owned(),selection};
        self.send_with_transport(store,conversation,selected,&review,source,Some(transport),
            max_active,max_active_bytes).await
    }

    async fn send_with_transport(
        &self,
        store: &IntentStore,
        conversation: &str,
        selected: &OwnerDevice,
        review: &ReviewedOffer,
        source: LinkedTransferSource,
        direct: Option<NativeDirectTransport>,
        max_active: usize,
        max_active_bytes: u64,
    ) -> Result<Submission> {
        if !public_id(conversation) || max_active == 0 {
            return Err("Original transfer owner unavailable");
        }
        let intent = SendIntent::new(selected, review, &source)?;
        let (actor, reserved, mut observation) = {
            let mut state = self.state()?;
            if state.active.len() >= max_active {
                return Err("Too many active linked transfers");
            }
            let total = state
                .active
                .values()
                .try_fold(source.bytes, |sum, a| sum.checked_add(a.intent.size))
                .ok_or("Linked transfer size budget exceeded")?;
            if total > max_active_bytes {
                return Err("Linked transfer size budget exceeded");
            }
            if state.active.contains_key(&intent.offer_id) {
                return Err("Original transfer already retained");
            }
            let transport = if let Some(transport)=direct {
                // Do not consume a legacy reviewed ID owned by any other
                // request. Durable exclusive reserve still rejects replays.
                if state.reviews.contains_key(&review.offer_id) {
                    return Err("Original offer ID already used by a reviewed request");
                }
                transport
            } else {
                let lease = state.reviews.get(&review.offer_id).filter(|lease|
                    lease.conversation == conversation && lease.review.selection == review.selection)
                    .cloned().ok_or("Original reviewed offer unavailable or already consumed")?;
                // Consume this exact legacy offer even if reservation fails.
                state.reviews.remove(&review.offer_id);
                lease.transport
            };
            // Exclusive durable original-ID reservation prevents a direct
            // call replay, including after process loss. Never allocate a
            // replacement identity or offer after an unknown result.
            let reserved = store.reserve(&intent, Some(conversation))?;
            let actor = Arc::new(Active {
                conversation: conversation.to_owned(),
                intent: intent.clone(),
                transport,
                observation: Arc::new(AsyncMutex::new(None)),
                history_limit: max_active,
            });
            let observation = actor
                .observation
                .clone()
                .try_lock_owned()
                .map_err(|_| "Original transfer admission unavailable")?;
            state.active.insert(intent.offer_id.clone(), actor.clone());
            (actor, reserved, observation)
        };
        let manager = self.clone();
        let id = intent.clone();
        // Once the user's exact authorized original is durably reserved,
        // an abandoned tool request cannot destroy the worker or create a
        // second offer. Keep the fixed actor and its ID for reconciliation.
        let task = tokio::spawn(async move {
            let result = actor
                .transport
                .start(reserved, source.file.into())
                .await
                .and_then(|value| {
                    value
                        .validate(&actor.intent, None)
                        .map_err(StartFailure::Unknown)?;
                    Ok(value)
                });
            match result {
                Ok(value) => {
                    *observation = Some(value.clone());
                    let durable = matches!(&value, DirectObservation::Durable(_));
                    drop(observation);
                    if durable {
                        manager.finish(&actor, Some(&value))?;
                    }
                    Ok::<Submission, &'static str>(Submission::Observed {
                        original: id,
                        observation: value,
                    })
                }
                Err(StartFailure::NotAdmitted(error)) => {
                    drop(observation);
                    manager.finish(&actor, None)?;
                    Ok(Submission::NotAdmitted {
                        original: id,
                        error,
                    })
                }
                Err(StartFailure::Unknown(error)) => Ok(Submission::Unknown {
                    original: id,
                    error,
                }),
            }
        });
        match task.await {
            Ok(result) => result,
            Err(_) => Ok(Submission::Unknown {
                original: intent,
                error: "Original native admission worker unresolved",
            }),
        }
    }
    pub async fn observe(
        &self,
        load_original: impl FnOnce(&str, &str) -> Result<SendIntent>,
        id: &str,
        conversation: &str,
        selected: &OwnerDevice,
    ) -> Result<DirectObservation> {
        if let Some(actor) = self.active(id, conversation, selected)? {
            let mut observation = actor.observation.lock().await;
            let next =
                super::observe(&actor.transport, &actor.intent, observation.as_ref()).await?;
            *observation = Some(next.clone());
            let durable = matches!(&next, DirectObservation::Durable(_));
            drop(observation);
            if durable {
                self.finish(&actor, Some(&next))?;
            }
            return Ok(next);
        }
        // Recover only a durable original authorized by the conversation.
        // A new process can inspect exact status; it cannot adopt the old
        // actor's cancellation authority (the provider also checks this).
        let original = load_original(id, conversation)?;
        if original.offer_id != id
            || original.owner != selected.owner
            || original.account != selected.account
            || original.device != selected.device
        {
            return Err("Original linked transfer owner changed");
        }
        let prior = self
            .state()?
            .history
            .iter()
            .find(|(key, _)| key == id)
            .map(|(_, value)| value.clone());
        let transport = NativeDirectTransport::open().await?;
        super::observe(&transport, &original, prior.as_ref()).await
    }
    pub async fn cancel(
        &self,
        id: &str,
        conversation: &str,
        selected: &OwnerDevice,
    ) -> Result<DirectObservation> {
        let actor = self
            .active(id, conversation, selected)?
            .ok_or("Original Control process no longer owns cancellation; observe status")?;
        let mut prior = actor.observation.lock().await;
        // Only a current actual retained actor permits the explicit original
        // cancel; a stale cached Prepared row is insufficient.
        let current = super::observe(&actor.transport, &actor.intent, prior.as_ref()).await?;
        *prior = Some(current.clone());
        if matches!(&current, DirectObservation::Durable(_)) {
            drop(prior);
            self.finish(&actor, Some(&current))?;
            return Err("Original transfer already retired; observe its receipt");
        }
        let action = CancelOriginal::reviewed(&actor.intent, &current)?;
        let result = action.attempt(&actor.transport).await?;
        *prior = Some(result.clone());
        let durable = matches!(&result, DirectObservation::Durable(_));
        drop(prior);
        if durable {
            self.finish(&actor, Some(&result))?;
        }
        Ok(result)
    }
}

#[cfg(test)]
mod admission_tests {
    use super::*;
    use std::io::Write;
    #[test]
    fn obsolete_pending_roster_drop_cannot_remove_successor() {
        let manager = NativeTransferManager::default();
        let conversation = "a".repeat(64);
        manager.state().unwrap().roster_sequence.insert(conversation.clone(), 1);
        let old = PendingRoster { manager: &manager, conversation: &conversation, sequence: 1 };
        manager.state().unwrap().roster_sequence.insert(conversation.clone(), 2);
        let next = PendingRoster { manager: &manager, conversation: &conversation, sequence: 2 };
        drop(old);
        assert_eq!(manager.state().unwrap().roster_sequence.get(&conversation), Some(&2));
        drop(next);
        assert!(!manager.state().unwrap().roster_sequence.contains_key(&conversation));
    }
    #[tokio::test]
    async fn cancelled_direct_send_never_reserves_original_or_opens_provider() {
        use std::os::unix::fs::PermissionsExt;
        let root = tempfile::tempdir().unwrap();
        std::fs::set_permissions(root.path(), std::fs::Permissions::from_mode(0o700)).unwrap();
        let store = IntentStore::open(root.path()).unwrap();
        let manager = NativeTransferManager::default();
        let selected = OwnerDevice { owner: "a".repeat(64), account: "b".repeat(64), device: "c".repeat(64) };
        let conversation = "d".repeat(64);
        let id = "e".repeat(32);
        let mut file = tempfile::tempfile_in(root.path()).unwrap();
        file.write_all(b"data").unwrap();
        let source = LinkedTransferSource { file, name: "fixture.bin".into(), bytes: 4, sha256: "f".repeat(64) };
        let cancellation = tokio_util::sync::CancellationToken::new();
        cancellation.cancel();
        let result = manager.send_direct(&store, &conversation, &selected, &id, source, &cancellation, 1, 4).await;
        assert_eq!(result.unwrap_err(), "Linked transfer request cancelled before submission");
        assert!(store.load(&id, Some(&conversation)).is_err());
        assert!(manager.state().unwrap().active.is_empty());
        assert_eq!(std::fs::read_dir(root.path().join("linked-transfer-intents-v1")).unwrap().count(), 0);
    }
}
