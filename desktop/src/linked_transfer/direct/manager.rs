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
impl NativeTransferManager {
    fn state(&self) -> Result<std::sync::MutexGuard<'_, State>> {
        self.0
            .lock()
            .map_err(|_| "Original transfer state unavailable")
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
            let lease = state
                .reviews
                .get(&review.offer_id)
                .filter(|lease| {
                    lease.conversation == conversation && lease.review.selection == review.selection
                })
                .cloned()
                .ok_or("Original reviewed offer unavailable or already consumed")?;
            // Consume this exact reviewed offer even if local durable
            // reservation fails. There is never an automatic second offer.
            state.reviews.remove(&review.offer_id);
            let reserved = store.reserve(&intent, Some(conversation))?;
            let actor = Arc::new(Active {
                conversation: conversation.to_owned(),
                intent: intent.clone(),
                transport: lease.transport,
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
