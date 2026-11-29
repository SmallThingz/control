use super::*;
use crate::tools::Phone;
use rmcp::{service::serve_directly, transport::OneshotTransport};
use std::sync::{Arc, Mutex};

fn submission_only(value: &Value) {
    assert!(
        value.as_object().unwrap().keys().all(|key| matches!(
            key.as_str(),
            "id" | "outcome" | "receipt_proof" | "cancel_proof" | "approval_proof"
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
        assert_eq!(this.approve().await.unwrap()["outcome"], "awaiting_approval");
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
            offer["integration_offer"]["request"]["id"],
            this.issued["id"]
        );
        assert_eq!(
            offer["integration_offer"]["request"]["provider_request"],
            json!({"op":"request_enable","provider":"dev.fixture/Service"})
        );
        assert!(offer["integration_offer"]["agent_accept"].is_null());
        this.endpoint("poll", json!({"visible_approval":this.issued["id"]}))
            .await
            .unwrap();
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

    async fn approve(&self) -> Result<Value, String> {
        apps(
            &self.owner,
            "respond_enable",
            json!({"id":self.issued["id"],"decision":"accept"}),
        )
        .await
    }

    async fn continue_approval(&self, phone: &Phone, proof: Value, decision: &str) -> Result<Value, String> {
        apps(phone, "respond_enable", json!({
            "id":self.issued["id"], "decision":decision, "approval_proof":proof
        })).await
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
async fn request_enable_approval_proof_continues_only_the_same_visible_request() {
    let e = Enable::pending(true).await;
    let proof = e.issued["approval_proof"].clone();
    assert_eq!(proof.as_str().unwrap().len(), 64);
    assert_ne!(proof, e.issued["receipt_proof"]);
    assert_ne!(proof, e.issued["cancel_proof"]);
    assert!(apps(&e.other, "respond_enable", json!({
        "id":e.issued["id"],"decision":"accept"
    })).await.is_err());
    let receipt = tool(&e.other, "job", json!({
        "id":e.issued["id"],"receipt_proof":e.issued["receipt_proof"]
    })).await.unwrap();
    assert!(receipt.get("approval_proof").is_none());
    let poll = e.endpoint("poll", json!({"visible_approval":e.issued["id"]})).await.unwrap();
    assert!(!poll.to_string().contains(proof.as_str().unwrap()));
    assert!(poll["integration_offer"]["agent_accept"].is_null());
    let accepted = e.continue_approval(&e.other, proof.clone(), "accept").await.unwrap();
    assert_eq!(accepted, json!({"id":e.issued["id"],"outcome":"awaiting_approval"}));
    assert_eq!(e.continue_approval(&e.other, proof.clone(), "accept").await.unwrap(), accepted);
    assert!(e.continue_approval(&e.owner, proof, "reject").await.is_err());
    assert_eq!(e.endpoint("poll", json!({"visible_approval":e.issued["id"]})).await.unwrap()["integration_offer"]["agent_accept"], true);
    // Approval remains a response to the existing prompt, not a completed enable.
    assert_eq!(e.receipt().await["outcome"], "awaiting_approval");
    assert!(e.receipt().await.get("mcp_result").is_none());
}

#[tokio::test(flavor = "current_thread")]
async fn request_enable_approval_proof_invalid_never_falls_back_to_original_owner() {
    let e = Enable::pending(true).await;
    for proof in [json!("0".repeat(64)), json!("bad"), Value::Null, json!(42),
        e.issued["receipt_proof"].clone(), e.issued["cancel_proof"].clone()] {
        assert!(e.continue_approval(&e.owner, proof, "accept").await.is_err());
        assert!(e.endpoint("poll", json!({"visible_approval":e.issued["id"]})).await.unwrap()["integration_offer"]["agent_accept"].is_null());
    }
    // A real reference capability for a different job is not approval authority.
    let reference = e.hub.lock().unwrap().submit("reference-owner", "android",
        serde_json::from_value(json!({"action":"browser_links"})).unwrap(),
        Continuations { issue_reference: true, ..Default::default() }).unwrap();
    assert!(e.continue_approval(&e.owner, reference["ref_proof"].clone(), "accept").await.is_err());
    assert!(apps(&e.other, "respond_enable", json!({
        "id":reference["id"],"decision":"accept","approval_proof":e.issued["approval_proof"]
    })).await.is_err());
    assert!(e.receipt().await.get("approval_proof").is_none());
    // Legacy owner behavior remains available only when the proof is omitted.
    e.approve().await.unwrap();
}

#[tokio::test(flavor = "current_thread")]
async fn request_enable_approval_proof_cannot_be_retrofitted_or_issued_for_other_operations() {
    let e = Enable::pending(false).await;
    let mut later = e.input_with_key('b').await;
    later["approval_continuation"] = json!(true);
    assert!(apps(&e.owner, "request_enable", later).await.is_err());
    let mut changed_replay = e.input.clone();
    changed_replay["approval_continuation"] = json!(true);
    assert!(apps(&e.owner, "request_enable", changed_replay).await.is_err());
    assert_eq!(apps(&e.other, "request_enable", e.input.clone()).await.unwrap(), e.issued);
    assert!(e.issued.get("approval_proof").is_none());
    assert!(e.hub.lock().unwrap().jobs.front().unwrap().approval_proof.is_none());
    assert!(apps(&e.owner, "providers", json!({"approval_continuation":true})).await.is_err());
    e.approve().await.unwrap();
}

#[tokio::test(flavor = "current_thread")]
async fn request_enable_approval_proof_requires_current_visible_prompt() {
    for hidden in [true, false] {
        let e = Enable::pending(true).await;
        if hidden {
            e.endpoint("poll", json!({})).await.unwrap();
        } else {
            BOOT_SECONDS.set(Some(102)); // exactly the existing two-second freshness bound
        }
        assert!(e.continue_approval(&e.other, e.issued["approval_proof"].clone(), "accept").await.is_err());
        e.endpoint("poll", json!({"visible_approval":e.issued["id"]})).await.unwrap();
        e.continue_approval(&e.other, e.issued["approval_proof"].clone(), "accept").await.unwrap();
    }
}

#[tokio::test(flavor = "current_thread")]
async fn request_enable_approval_proof_replay_does_not_renew_deadline_or_pairing() {
    let e = Enable::pending(true).await;
    e.renew_until(219);
    e.endpoint("poll", json!({"visible_approval":e.issued["id"]})).await.unwrap();
    assert_eq!(apps(&e.other, "request_enable", e.input.clone()).await.unwrap(), e.issued);
    let mut coalesced = e.input_with_key('b').await;
    coalesced["approval_continuation"] = json!(true);
    let reused = apps(&e.owner, "request_enable", coalesced).await.unwrap();
    assert_eq!(reused["id"], e.issued["id"]);
    assert_eq!(reused["approval_proof"], e.issued["approval_proof"]);
    BOOT_SECONDS.set(Some(220));
    assert!(e.continue_approval(&e.other, e.issued["approval_proof"].clone(), "accept").await.is_err());
    assert_eq!(e.receipt().await["outcome"], "expired");
    assert!(e.hub.lock().unwrap().jobs.front().unwrap().approval_proof.is_none());
    assert_eq!(apps(&e.other, "request_enable", e.input.clone()).await.unwrap(), e.issued);
    assert!(e.continue_approval(&e.other, e.issued["approval_proof"].clone(), "accept").await.is_err());
}

#[tokio::test(flavor = "current_thread")]
async fn request_enable_approval_proof_does_not_survive_disconnect_or_app_control_withdrawal() {
    for withdrawal in ["disconnect", "revoke", "suspend"] {
        let e = Enable::pending(true).await;
        {
            let mut hub = e.hub.lock().unwrap();
            match withdrawal {
                "disconnect" => {
                    hub.disconnect();
                    hub.connect(vec!["android".into()], AppControlAdmission::Enabled, vec![], 0).unwrap();
                }
                "revoke" => { hub.revoke_app_control().unwrap(); }
                _ => {
                    let epoch = hub.session.as_ref().unwrap().app_control.as_ref().unwrap().epoch;
                    hub.set_app_control_enabled(epoch, false).unwrap();
                }
            }
            assert!(hub.jobs.iter().all(|job| job.approval_proof.is_none()));
        }
        assert!(e.continue_approval(&e.other, e.issued["approval_proof"].clone(), "accept").await.is_err());
    }
}

#[tokio::test(flavor = "current_thread")]
async fn request_enable_approval_proof_preserves_denial_and_refuses_after_claim() {
    for decision in ["reject", "accept"] {
        let e = Enable::pending(true).await;
        let proof = e.issued["approval_proof"].clone();
        e.continue_approval(&e.other, proof.clone(), decision).await.unwrap();
        let opposite = if decision == "reject" { "accept" } else { "reject" };
        assert!(e.continue_approval(&e.owner, proof.clone(), opposite).await.is_err());
        if decision == "accept" {
            e.endpoint("claim", json!({"id":e.issued["id"]})).await.unwrap();
        } else {
            e.endpoint("result", json!({"id":e.issued["id"],"outcome":"denied"})).await.unwrap();
        }
        assert!(e.continue_approval(&e.other, proof, decision).await.is_err());
        assert_eq!(e.receipt().await["outcome"], if decision == "accept" { "claimed" } else { "denied" });
    }
}

#[tokio::test(flavor = "current_thread")]
async fn request_enable_public_deadline_rejects_first_receipt_or_approval_after_expiry() {
    for claimed in [false, true] {
        for first in ["receipt", "approval"] {
            let e = Enable::new(claimed).await;
            e.renew_until(219); // one second before the original 120-second deadline
            e.endpoint("poll", json!({"visible_approval":e.issued["id"]}))
                .await
                .unwrap();
            assert_eq!(
                e.receipt().await["outcome"],
                if claimed {
                    "claimed"
                } else {
                    "awaiting_approval"
                }
            );
            if !claimed {
                assert_eq!(e.receipt().await["prompt_visible"], true);
                e.approve().await.unwrap();
            }
            BOOT_SECONDS.set(Some(220));
            // No phone authentication or manual sweep between the clock change
            // and this public call. A still-fresh visible prompt must not win.
            let terminal = e.terminal(claimed, "expired");
            if first == "receipt" {
                assert_eq!(e.receipt().await, terminal);
            } else {
                assert!(e.approve().await.is_err());
            }
            assert_eq!(e.receipt().await, terminal);
            assert!(e.approve().await.is_err());
            // The longer-lived proof permits only the exact terminal receipt,
            // with no enabled result, route, tools or newly issued capability.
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
            assert_eq!(e.receipt().await, terminal);
        }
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
                "awaiting_approval"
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
        assert!(e.approve().await.is_err());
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
        assert!(e.approve().await.is_err());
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
        assert_eq!(poll["integration_offer"]["request"]["id"], fresh["id"]);
        assert!(poll["integration_offer"]["agent_accept"].is_null());
        // A fresh request still needs a freshly observed visible prompt.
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
                    "awaiting_approval"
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
            assert!(e.approve().await.is_err());
            assert_eq!(
                tool(&e.owner, "mode", json!({})).await.unwrap()["connected"],
                false
            );
            e.reject_late_completion(StatusCode::GONE).await;
        }
    }
}
