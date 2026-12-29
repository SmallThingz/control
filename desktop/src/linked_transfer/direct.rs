// SPDX-License-Identifier: MIT
//! Source-only typed direct transfer integration. Provider modes are not yet
//! qualified; the Exchange tool does not select this module. A future shared
//! MySync ABI adapter implements this trait, never a subprocess or CLI shim.
use super::*;
use std::os::fd::OwnedFd;
mod native;
pub(crate) use native::NativeDirectTransport;
mod manager;
pub(crate) use manager::NativeTransferManager;

#[derive(Clone, Debug, PartialEq, Eq)]
pub(crate) enum DirectObservation {
    Retained {
        offer_id: String,
        cancellation_requested: bool,
        cancellation_dispatched: bool,
        receipt: Option<PublicReceipt>,
    },
    Durable(PublicReceipt),
}
impl DirectObservation {
    fn receipt(&self) -> Option<&PublicReceipt> {
        match self {
            Self::Retained { receipt, .. } => receipt.as_ref(),
            Self::Durable(receipt) => Some(receipt),
        }
    }
    pub(crate) fn validate(&self, intent: &SendIntent, prior: Option<&Self>) -> Result<()> {
        if let Some(receipt) = self.receipt() {
            receipt.original_identity(intent)?;
        }
        if let Some(previous) = prior {
            if matches!(previous, Self::Durable(_)) && matches!(self, Self::Retained { .. }) {
                return Err("Retired original transfer cannot become active again");
            }
            let before = previous.receipt();
            let after = self.receipt();
            if before.is_some() && after.is_none() {
                return Err("Original provider receipt disappeared");
            }
            if let (Some(before), Some(after)) = (before, after) {
                use Phase::*;
                let consistent = before.status == after.status
                    || match before.status {
                        Prepared => matches!(
                            after.status,
                            AwaitingAcceptance
                                | Sending
                                | FinishDispatched
                                | ReceiverSavedCleanupPending
                                | Completed
                                | LocalStoppedRemoteUnconfirmed
                                | Unresolved
                        ),
                        AwaitingAcceptance => matches!(
                            after.status,
                            Sending
                                | FinishDispatched
                                | ReceiverSavedCleanupPending
                                | Completed
                                | LocalStoppedRemoteUnconfirmed
                                | Unresolved
                        ),
                        Sending => matches!(
                            after.status,
                            FinishDispatched
                                | ReceiverSavedCleanupPending
                                | Completed
                                | LocalStoppedRemoteUnconfirmed
                                | Unresolved
                        ),
                        FinishDispatched => matches!(
                            after.status,
                            ReceiverSavedCleanupPending
                                | Completed
                                | LocalStoppedRemoteUnconfirmed
                                | Unresolved
                        ),
                        ReceiverSavedCleanupPending => after.status == Completed,
                        Unresolved => after.status == LocalStoppedRemoteUnconfirmed,
                        Completed | LocalStoppedRemoteUnconfirmed => false,
                    };
                if after.acknowledged < before.acknowledged || !consistent {
                    return Err("Original provider receipt regressed");
                }
            }
            if let (
                Self::Retained {
                    cancellation_requested: was_requested,
                    cancellation_dispatched: was_dispatched,
                    ..
                },
                Self::Retained {
                    cancellation_requested,
                    cancellation_dispatched,
                    ..
                },
            ) = (previous, self)
            {
                if *was_requested && !*cancellation_requested
                    || *was_dispatched && !*cancellation_dispatched
                {
                    return Err("Original provider cancellation regressed");
                }
            }
        }
        match self {
            Self::Retained {
                offer_id,
                cancellation_requested,
                cancellation_dispatched,
                ..
            } => {
                if offer_id != &intent.offer_id
                    || *cancellation_dispatched && !*cancellation_requested
                {
                    return Err("Original retained provider actor changed");
                }
            }
            Self::Durable(receipt) => {
                if !receipt.status.terminal()
                    && receipt.status != Phase::ReceiverSavedCleanupPending
                {
                    return Err("Original provider retirement not proven");
                }
            }
        }
        Ok(())
    }
}

/// Only actual typed MySync API implementation may implement this interface.
/// Start receives the *actual non-cloneable durable reservation* and original
/// already-authorized descriptor; never a filename to reopen or a second ID.
#[async_trait::async_trait]
pub(crate) trait DirectTransport: Send + Sync {
    async fn start(
        &self,
        reserved: ReservedIntent,
        source: OwnedFd,
    ) -> std::result::Result<DirectObservation, StartFailure>;
    async fn status(&self, original: &SendIntent) -> Result<DirectObservation>;
    async fn cancel(&self, original: &SendIntent) -> Result<DirectObservation>;
}

/// Caller keeps the same existing artifact budget and approved reviewed offer.
/// Post-reservation failures retain the exact original ID for reconciliation.
/// They are not returned as a plain pre-admission error or permission to replay.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub(crate) enum StartFailure {
    NotAdmitted(&'static str),
    Unknown(&'static str),
}
#[derive(Debug)]
pub(crate) enum Submission {
    Observed {
        original: SendIntent,
        observation: DirectObservation,
    },
    NotAdmitted {
        original: SendIntent,
        error: &'static str,
    },
    Unknown {
        original: SendIntent,
        error: &'static str,
    },
}
pub(crate) async fn observe<T: DirectTransport>(
    transport: &T,
    original: &SendIntent,
    prior: Option<&DirectObservation>,
) -> Result<DirectObservation> {
    let observed = transport.status(original).await?;
    observed.validate(original, prior)?;
    Ok(observed)
}

/// One explicit original cancellation attempt. Caller retains this consumed
/// state even if the result is unknown; no automatic reissue on another owner.
pub(crate) struct CancelOriginal<'a> {
    original: &'a SendIntent,
    previous: &'a DirectObservation,
}
impl<'a> CancelOriginal<'a> {
    pub fn reviewed(original: &'a SendIntent, previous: &'a DirectObservation) -> Result<Self> {
        previous.validate(original, None)?;
        match previous {
            DirectObservation::Retained {
                cancellation_requested: false,
                receipt,
                ..
            } if !receipt.as_ref().is_some_and(|r| {
                matches!(
                    r.status,
                    Phase::Completed | Phase::LocalStoppedRemoteUnconfirmed
                )
            }) =>
            {
                Ok(Self { original, previous })
            }
            _ => Err("Original transfer no longer cancellable; observe its receipt"),
        }
    }
    pub async fn attempt<T: DirectTransport>(self, transport: &T) -> Result<DirectObservation> {
        let observed = transport.cancel(self.original).await?;
        observed.validate(self.original, Some(self.previous))?;
        Ok(observed)
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    fn intent() -> SendIntent {
        SendIntent {
            offer_id: "f".repeat(32),
            owner: "a".repeat(64),
            review: "b".repeat(64),
            account: "c".repeat(64),
            device: "d".repeat(64),
            name: "fixture.bin".into(),
            size: 4,
            sha256: "e".repeat(64),
        }
    }
    fn receipt(i: &SendIntent, phase: Phase, acknowledged: u64) -> PublicReceipt {
        PublicReceipt {
            offer_id: i.offer_id.clone(),
            account: i.account.clone(),
            device: i.device.clone(),
            size: i.size,
            sha256: i.sha256.clone(),
            acknowledged,
            status: phase,
        }
    }
    fn retained(i: &SendIntent, value: PublicReceipt) -> DirectObservation {
        DirectObservation::Retained {
            offer_id: i.offer_id.clone(),
            cancellation_requested: false,
            cancellation_dispatched: false,
            receipt: Some(value),
        }
    }
    #[test]
    fn actual_snapshot_skip_allowed_but_no_false_retirement_or_cancel_after_complete() {
        let i = intent();
        let prepared = retained(&i, receipt(&i, Phase::Prepared, 0));
        let complete = retained(&i, receipt(&i, Phase::Completed, 4));
        assert!(complete.validate(&i, Some(&prepared)).is_ok());
        assert!(CancelOriginal::reviewed(&i, &complete).is_err());
        let durable = DirectObservation::Durable(receipt(&i, Phase::Completed, 4));
        assert!(durable.validate(&i, Some(&complete)).is_ok());
        assert!(complete.validate(&i, Some(&durable)).is_err());
    }
    #[test]
    fn retained_flags_and_foreign_or_regressed_receipt_refused() {
        let i = intent();
        let sending = retained(&i, receipt(&i, Phase::Sending, 3));
        let regressed = retained(&i, receipt(&i, Phase::Sending, 2));
        assert!(regressed.validate(&i, Some(&sending)).is_err());
        let mut foreign = receipt(&i, Phase::Sending, 3);
        foreign.device = "0".repeat(64);
        assert!(retained(&i, foreign).validate(&i, None).is_err());
        let flags = DirectObservation::Retained {
            offer_id: i.offer_id.clone(),
            cancellation_requested: false,
            cancellation_dispatched: true,
            receipt: None,
        };
        assert!(flags.validate(&i, None).is_err());
        let absent = DirectObservation::Retained {
            offer_id: i.offer_id.clone(),
            cancellation_requested: false,
            cancellation_dispatched: false,
            receipt: None,
        };
        assert!(absent.validate(&i, Some(&sending)).is_err());
    }
    #[test]
    fn durable_cleanup_debt_not_complete_until_exact_saved_receipt() {
        let i = intent();
        let pending =
            DirectObservation::Durable(receipt(&i, Phase::ReceiverSavedCleanupPending, 4));
        assert!(pending.validate(&i, None).is_ok());
        let complete = DirectObservation::Durable(receipt(&i, Phase::Completed, 4));
        assert!(complete.validate(&i, Some(&pending)).is_ok());
        assert!(pending.validate(&i, Some(&complete)).is_err());
    }
}
