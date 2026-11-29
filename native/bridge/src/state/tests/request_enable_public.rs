use super::*;
use crate::tools::Phone;
use rmcp::{service::serve_directly, transport::OneshotTransport};
use std::sync::{Arc, Mutex};

fn submission_only(value: &Value) {
    assert!(
        value.as_object().unwrap().keys().all(|key| matches!(
            key.as_str(),
            "id" | "outcome" | "receipt_proof" | "cancel_proof"
        )),
        "submission leaked a result or capability: {value}"
    );
}

fn enabled_result(id: &Value) -> Value {
    json!({"id":id,"outcome":"completed","mcp_result":{
        "op":"request_enable","status":"ok",
        "value":{"provider":"dev.fixture/Service","enabled":true}
    }})
}

// Exercise the real JSON-RPC tools/call dispatcher, including Phone::call_tool's
// sweep. Only transport/handshake and the monotonic clock are synthetic. No
// direct submit/receipt/sweep calls are allowed in the assertions below.
async fn tool(phone: &Phone, name: &str, arguments: Value) -> Result<Value, String> {
    let request = serde_json::from_value(json!({
        "jsonrpc":"2.0", "id":1, "method":"tools/call",
        "params":{"name":name,"arguments":arguments}
    }))
    .unwrap();
    let (transport, mut replies) = OneshotTransport::new(request);
    let service = serve_directly(phone.clone(), transport, None);
    let reply = serde_json::to_value(replies.recv().await.expect("public RPC response")).unwrap();
    service.waiting().await.unwrap();
    assert_eq!(reply["id"], 1);
    assert!(reply.get("error").is_none(), "{reply}");
    let result = &reply["result"];
    assert_eq!(result["content"].as_array().unwrap().len(), 1, "{reply}");
    let text = result["content"][0]["text"].as_str().unwrap();
    if result["isError"] == true {
        Err(text.to_owned())
    } else {
        Ok(serde_json::from_str(text).unwrap())
    }
}

async fn apps(phone: &Phone, name: &str, arguments: Value) -> Result<Value, String> {
    tool(
        phone,
        "mcp",
        json!({"source":"apps","tool":name,"arguments":arguments}),
    )
    .await
}

struct Enable {
    hub: Arc<Mutex<Hub>>,
    owner: Phone,
    other: Phone,
    session: Value,
    input: Value,
    issued: Value,
}

impl Enable {
    async fn new(claimed: bool) -> Self {
        let this = Self::pending(false).await;
        assert!(this.issued.get("approval_proof").is_none());
        assert_eq!(this.receipt().await["outcome"], "awaiting_provider_consent");
        if claimed {
            this.endpoint("claim", json!({"id":this.issued["id"]}))
                .await
                .unwrap();
        }
        this
    }

    async fn pending(approval_continuation: bool) -> Self {
        let mut hub = paired_with_test_clock();
        hub.admit_app_control().unwrap();
        hub.set_app_control_enabled(1, true).unwrap();
        let session = json!(hub.session.as_ref().unwrap().id);
        let hub = Arc::new(Mutex::new(hub));
        let owner = Phone::new(hub.clone(), None);
        let other = Phone::new(hub.clone(), None);
        let mut this = Self {
            hub,
            owner,
            other,
            session,
            input: Value::Null,
            issued: Value::Null,
        };
        this.input = this.input_with_key('a').await;
        if approval_continuation {
            this.input["approval_continuation"] = json!(true);
        }
        this.issued = apps(&this.owner, "request_enable", this.input.clone())
            .await
            .unwrap();
        submission_only(&this.issued);
        assert_eq!(this.issued["outcome"], "queued");
        assert_eq!(this.issued["receipt_proof"].as_str().unwrap().len(), 64);
        assert_eq!(this.issued["cancel_proof"].as_str().unwrap().len(), 64);
        let offer = this.endpoint("poll", json!({})).await.unwrap();
        assert_eq!(
            offer["provider_consent_offer"]["request"]["id"],
            this.issued["id"]
        );
        assert_eq!(
            offer["provider_consent_offer"]["request"]["provider_request"],
            json!({"op":"request_enable","provider":"dev.fixture/Service"})
        );
        assert_eq!(
            offer["provider_consent_offer"].as_object().unwrap().len(),
            2
        );
        assert_eq!(offer["provider_consent_offer"]["remaining_ms"], 120_000);
        assert!(offer.get("integration_offer").is_none());
        assert!(offer["request"].is_null());
        this
    }

    async fn input_with_key(&self, nonce: char) -> Value {
        let mode = tool(&self.owner, "mode", json!({})).await.unwrap();
        json!({"provider":"dev.fixture/Service", "cancel_continuation":true,
            "request_key":format!("{}.{}.{}", mode["request_scope"].as_str().unwrap(),
                mode["request_time"].as_u64().unwrap(), nonce.to_string().repeat(64))})
    }

    // Synthetic phone-side HTTP handler calls, entirely in process. Unlike the
    // MCP helper these authenticate/sweep, so never use them before the first
    // MCP assertion at an expiry boundary.
    async fn endpoint(&self, op: &str, mut fields: Value) -> Result<Value, StatusCode> {
        fields["session"] = self.session.clone();
        crate::phone(
            axum::extract::State(self.hub.clone()),
            format!("/phone/{op}").parse().unwrap(),
            axum::Json(fields),
        )
        .await
        .map(|value| value.0)
    }

    fn renew_until(&self, seconds: u64) {
        renew_test_pairing_until(&mut self.hub.lock().unwrap(), seconds);
    }

    async fn deprecated_response(&self) -> Result<Value, String> {
        apps(
            &self.owner,
            "respond_enable",
            json!({"id":self.issued["id"],"decision":"accept"}),
        )
        .await
    }

    async fn receipt(&self) -> Value {
        tool(&self.owner, "job", json!({"id":self.issued["id"]}))
            .await
            .unwrap()
    }

    fn terminal(&self, claimed: bool, unclaimed: &str) -> Value {
        json!({"id":self.issued["id"],"outcome":if claimed { "unknown" } else { unclaimed }})
    }

    async fn reject_late_completion(&self, expected: StatusCode) {
        assert_eq!(
            self.endpoint("claim", json!({"id":self.issued["id"]}))
                .await,
            Err(expected)
        );
        assert_eq!(
            self.endpoint("result", enabled_result(&self.issued["id"]))
                .await,
            Err(expected)
        );
    }
}

#[tokio::test(flavor = "current_thread")]
async fn request_enable_public_valid_completion_is_accepted_before_the_deadline() {
    let e = Enable::new(true).await;
    e.renew_until(219);
    // Positive control: the identical report rejected after expiry is valid
    // through the same public phone handler immediately before the boundary.
    let result = enabled_result(&e.issued["id"]);
    assert_eq!(
        e.endpoint("result", result.clone()).await.unwrap(),
        json!({"ok":true})
    );
    assert_eq!(e.receipt().await, result);
    assert_eq!(
        tool(
            &e.other,
            "job",
            json!({"id":e.issued["id"],
        "receipt_proof":e.issued["receipt_proof"]})
        )
        .await
        .unwrap(),
        result
    );
}

#[tokio::test(flavor = "current_thread")]
async fn request_enable_legacy_flag_is_ignored_and_decisions_stay_with_provider() {
    let e = Enable::pending(true).await;
    let mut replay = e.input.clone();
    replay
        .as_object_mut()
        .unwrap()
        .remove("approval_continuation");
    assert_eq!(
        apps(&e.other, "request_enable", replay.clone())
            .await
            .unwrap(),
        e.issued
    );
    replay["approval_continuation"] = json!("invalid");
    assert!(apps(&e.owner, "request_enable", replay).await.is_err());
    assert!(
        apps(
            &e.other,
            "request_enable",
            json!({"provider":"dev.fixture/Service"})
        )
        .await
        .is_err()
    );
    assert!(
        tool(&e.other, "job", json!({"id":e.issued["id"]}))
            .await
            .is_err()
    );
    let poll = e
        .endpoint("poll", json!({"visible_approval":e.issued["id"]}))
        .await
        .unwrap();
    assert!(poll["provider_consent_offer"].get("agent_accept").is_none());
    for phone in [&e.owner, &e.other] {
        for decision in ["accept", "reject"] {
            let error = apps(phone, "respond_enable", json!({
                "id":e.issued["id"],"decision":decision,"approval_proof":e.issued["receipt_proof"]
            })).await.unwrap_err();
            assert!(error.contains("deprecated"), "{error}");
        }
    }
    assert_eq!(
        e.receipt().await,
        json!({"id":e.issued["id"],"outcome":"awaiting_provider_consent"})
    );
    assert_eq!(
        e.endpoint("result", enabled_result(&e.issued["id"])).await,
        Err(StatusCode::CONFLICT)
    );
    e.endpoint("claim", json!({"id":e.issued["id"]}))
        .await
        .unwrap();
    let mut wrong_provider = enabled_result(&e.issued["id"]);
    wrong_provider["mcp_result"]["value"]["provider"] = json!("dev.other/Service");
    assert_eq!(
        e.endpoint("result", wrong_provider).await,
        Err(StatusCode::BAD_REQUEST)
    );
    let denial = json!({"id":e.issued["id"],"outcome":"denied"});
    e.endpoint("result", denial.clone()).await.unwrap();
    e.endpoint("result", denial.clone()).await.unwrap(); // Lost report acknowledgement.
    assert_eq!(
        apps(&e.owner, "request_enable", e.input.clone())
            .await
            .unwrap(),
        e.issued
    );
    assert_eq!(
        e.endpoint("poll", json!({})).await.unwrap(),
        json!({"request":null})
    );
    assert_eq!(e.receipt().await, denial);
    e.reject_late_completion(StatusCode::CONFLICT).await;
}

#[tokio::test(flavor = "current_thread")]
async fn request_enable_offer_shares_poll_and_claim_returns_original_remaining_time() {
    let e = Enable::pending(false).await;
    let discovery = apps(&e.owner, "discover", json!({})).await.unwrap();
    e.renew_until(219);
    let poll = e.endpoint("poll", json!({})).await.unwrap();
    assert_eq!(poll["request"]["id"], discovery["id"]);
    assert_eq!(
        poll["provider_consent_offer"]["request"]["id"],
        e.issued["id"]
    );
    assert_eq!(poll["provider_consent_offer"]["remaining_ms"], 1_000);
    assert_eq!(
        e.endpoint("claim", json!({"id":e.issued["id"]}))
            .await
            .unwrap(),
        json!({"ok":true,"remaining_ms":1_000})
    );
    assert_eq!(
        e.endpoint("claim", json!({"id":e.issued["id"]})).await,
        Err(StatusCode::CONFLICT)
    );
    assert!(
        e.endpoint("poll", json!({}))
            .await
            .unwrap()
            .get("provider_consent_offer")
            .is_none()
    );
}

#[tokio::test(flavor = "current_thread")]
async fn request_enable_public_cancel_proof_only_cancels_before_claim() {
    for claimed in [false, true] {
        let e = Enable::new(claimed).await;
        let mut args = json!({"id":e.issued["id"],"op":"cancel"});
        assert!(tool(&e.other, "job", args.clone()).await.is_err());
        args["cancel_proof"] = e.issued["receipt_proof"].clone();
        assert!(tool(&e.other, "job", args.clone()).await.is_err());
        args["cancel_proof"] = e.issued["cancel_proof"].clone();
        let cancelled = tool(&e.other, "job", args).await;
        if claimed {
            assert!(cancelled.is_err());
            assert_eq!(e.receipt().await["outcome"], "claimed");
        } else {
            assert_eq!(cancelled.unwrap()["outcome"], "cancelled");
            e.reject_late_completion(StatusCode::CONFLICT).await;
        }
        assert_eq!(
            e.endpoint("poll", json!({})).await.unwrap(),
            json!({"request":null})
        );
    }
}

#[tokio::test(flavor = "current_thread")]
async fn request_enable_public_deadline_rejects_late_claim_and_result() {
    for claimed in [false, true] {
        let e = Enable::new(claimed).await;
        e.renew_until(219);
        if !claimed {
            let poll = e.endpoint("poll", json!({})).await.unwrap();
            assert_eq!(poll["provider_consent_offer"]["remaining_ms"], 1_000);
        }
        BOOT_SECONDS.set(Some(220));
        let terminal = e.terminal(claimed, "expired");
        assert_eq!(e.receipt().await, terminal);
        assert_eq!(
            tool(
                &e.other,
                "job",
                json!({"id":e.issued["id"],
                "receipt_proof":e.issued["receipt_proof"]})
            )
            .await
            .unwrap(),
            terminal
        );
        e.reject_late_completion(StatusCode::CONFLICT).await;
        assert_eq!(
            e.endpoint("poll", json!({})).await.unwrap(),
            json!({"request":null})
        );
    }
}

#[tokio::test(flavor = "current_thread")]
async fn request_enable_public_reused_keys_do_not_renew_the_request_deadline() {
    for claimed in [false, true] {
        let e = Enable::new(claimed).await;
        e.renew_until(219);
        // Same-key replay recovers its historical submission, while a new key
        // for the same owner/provider coalesces onto the pending consent.
        assert_eq!(
            apps(&e.owner, "request_enable", e.input.clone())
                .await
                .unwrap(),
            e.issued
        );
        let second_input = e.input_with_key('b').await;
        let reused = apps(&e.owner, "request_enable", second_input.clone())
            .await
            .unwrap();
        submission_only(&reused);
        assert_eq!(reused["id"], e.issued["id"]);
        assert_eq!(reused["receipt_proof"], e.issued["receipt_proof"]);
        assert_eq!(
            reused["outcome"],
            if claimed {
                "claimed"
            } else {
                "awaiting_provider_consent"
            }
        );
        if claimed {
            assert!(reused.get("cancel_proof").is_none());
        }

        BOOT_SECONDS.set(Some(220));
        // Replay itself must enter the public expiry gate. A cached reply is
        // historical, not evidence that the job is still active or enabled.
        assert_eq!(
            apps(&e.owner, "request_enable", second_input)
                .await
                .unwrap(),
            reused
        );
        let terminal = e.terminal(claimed, "expired");
        assert_eq!(e.receipt().await, terminal);
        assert_eq!(
            apps(&e.owner, "request_enable", e.input.clone())
                .await
                .unwrap(),
            e.issued
        );
        assert!(e.deprecated_response().await.is_err());
        e.reject_late_completion(StatusCode::CONFLICT).await;
        assert_eq!(
            e.endpoint("poll", json!({})).await.unwrap(),
            json!({"request":null})
        );
        assert_eq!(e.receipt().await, terminal);
    }
}

#[tokio::test(flavor = "current_thread")]
async fn request_enable_public_reused_key_cannot_extend_proofs_or_authorize_a_replacement() {
    for claimed in [false, true] {
        let e = Enable::new(claimed).await;
        e.renew_until(219);
        let second_input = e.input_with_key('b').await;
        let reused = apps(&e.owner, "request_enable", second_input.clone())
            .await
            .unwrap();
        submission_only(&reused);
        assert_eq!(reused["id"], e.issued["id"]);
        assert_eq!(reused["receipt_proof"], e.issued["receipt_proof"]);
        e.renew_until(399); // original key/proofs still valid; job already terminal
        let terminal = e.terminal(claimed, "expired");
        assert_eq!(
            tool(
                &e.other,
                "job",
                json!({"id":e.issued["id"],
            "receipt_proof":reused["receipt_proof"]})
            )
            .await
            .unwrap(),
            terminal
        );
        assert_eq!(
            tool(
                &e.other,
                "job",
                json!({"id":e.issued["id"],"op":"cancel",
            "cancel_proof":e.issued["cancel_proof"]})
            )
            .await
            .unwrap(),
            terminal
        );
        assert_eq!(
            apps(&e.owner, "request_enable", e.input.clone())
                .await
                .unwrap(),
            e.issued
        );

        BOOT_SECONDS.set(Some(400));
        // The second key lives until 519, but must not extend proofs minted at
        // 100. Even its cached proof strings are unusable at the original expiry.
        assert_eq!(
            apps(&e.owner, "request_enable", second_input)
                .await
                .unwrap(),
            reused
        );
        let error = apps(&e.owner, "request_enable", e.input.clone())
            .await
            .unwrap_err();
        assert!(error.contains("Request key has expired"), "{error}");
        for (op, field) in [("get", "receipt_proof"), ("cancel", "cancel_proof")] {
            let mut input = json!({"id":e.issued["id"],"op":op});
            input[field] = e.issued[field].clone();
            assert_eq!(
                tool(&e.other, "job", input).await.unwrap_err(),
                "Unknown request"
            );
        }
        assert!(
            tool(&e.other, "job", json!({"id":e.issued["id"]}))
                .await
                .is_err()
        );
        assert_eq!(e.receipt().await, terminal); // owner history remains readable
        assert!(e.deprecated_response().await.is_err());
        e.reject_late_completion(StatusCode::CONFLICT).await;
        assert_eq!(
            e.endpoint("poll", json!({})).await.unwrap(),
            json!({"request":null})
        );

        let fresh_input = e.input_with_key('c').await;
        let fresh = apps(&e.owner, "request_enable", fresh_input).await.unwrap();
        submission_only(&fresh);
        assert_ne!(fresh["id"], e.issued["id"]);
        assert_ne!(fresh["receipt_proof"], e.issued["receipt_proof"]);
        assert_eq!(fresh["outcome"], "queued");
        for (op, field) in [("get", "receipt_proof"), ("cancel", "cancel_proof")] {
            let mut input = json!({"id":fresh["id"],"op":op});
            input[field] = e.issued[field].clone();
            assert_eq!(
                tool(&e.other, "job", input).await.unwrap_err(),
                "Unknown request"
            );
        }
        let poll = e.endpoint("poll", json!({})).await.unwrap();
        assert_eq!(poll["provider_consent_offer"]["request"]["id"], fresh["id"]);
        assert!(poll["provider_consent_offer"].get("agent_accept").is_none());
        // The replacement has its own provider consent flow.
        assert!(
            apps(
                &e.owner,
                "respond_enable",
                json!({"id":fresh["id"],"decision":"accept"})
            )
            .await
            .is_err()
        );
    }
}

#[tokio::test(flavor = "current_thread")]
async fn request_enable_public_lease_expiry_revokes_replay_and_proofs_without_phone_traffic() {
    for claimed in [false, true] {
        for first in ["receipt", "replay"] {
            let e = Enable::new(claimed).await;
            BOOT_SECONDS.set(Some(144));
            assert_eq!(
                apps(&e.owner, "request_enable", e.input.clone())
                    .await
                    .unwrap(),
                e.issued
            );
            assert_eq!(
                tool(
                    &e.other,
                    "job",
                    json!({"id":e.issued["id"],
                "receipt_proof":e.issued["receipt_proof"]})
                )
                .await
                .unwrap()["outcome"],
                if claimed {
                    "claimed"
                } else {
                    "awaiting_provider_consent"
                }
            );
            BOOT_SECONDS.set(Some(145));
            if first == "receipt" {
                assert_eq!(
                    tool(
                        &e.other,
                        "job",
                        json!({"id":e.issued["id"],
                    "receipt_proof":e.issued["receipt_proof"]})
                    )
                    .await
                    .unwrap_err(),
                    "Unknown request"
                );
            } else {
                assert!(
                    apps(&e.owner, "request_enable", e.input.clone())
                        .await
                        .is_err()
                );
            }
            assert_eq!(e.receipt().await, e.terminal(claimed, "cancelled"));
            for (op, field) in [("get", "receipt_proof"), ("cancel", "cancel_proof")] {
                let mut input = json!({"id":e.issued["id"],"op":op});
                input[field] = e.issued[field].clone();
                assert_eq!(
                    tool(&e.other, "job", input).await.unwrap_err(),
                    "Unknown request"
                );
            }
            assert!(
                apps(&e.owner, "request_enable", e.input.clone())
                    .await
                    .is_err()
            );
            assert!(e.deprecated_response().await.is_err());
            assert_eq!(
                tool(&e.owner, "mode", json!({})).await.unwrap()["connected"],
                false
            );
            e.reject_late_completion(StatusCode::GONE).await;
        }
    }
}
