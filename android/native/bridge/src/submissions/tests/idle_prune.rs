use super::*;
use std::cell::Cell;

thread_local! {
    static IDLE_BOOT_SECONDS: Cell<Option<u64>> = const { Cell::new(Some(100)) };
}

fn idle_clock() -> Option<Duration> {
    IDLE_BOOT_SECONDS.get().map(Duration::from_secs)
}

fn idle_cache() -> Submissions {
    IDLE_BOOT_SECONDS.set(Some(100));
    Submissions {
        scope: "idle-scope".into(),
        clock: RequestClock::new(idle_clock, Duration::from_secs(1_700_000_000)),
        replies: HashMap::new(),
        usage: Arc::default(),
        next_expiry: None,
    }
}

fn idle_pairing() -> (Hub, String) {
    let mut hub = Hub::default();
    let paired = hub
        .connect(
            vec!["android".into()],
            AppControlAdmission::Unadmitted,
            vec!["android".into()],
            0,
        )
        .unwrap();
    let id = paired["session"].as_str().unwrap().to_owned();
    *hub.submissions().unwrap() = idle_cache();
    hub.authenticate(&id).unwrap();
    (hub, id)
}

// Same authenticate -> poll sequence as the phone route. No new submission/check
// occurs while time advances; keep heartbeat gaps below the existing pairing lease.
fn poll_until(hub: &mut Hub, id: &str, target: u64) {
    let mut now = IDLE_BOOT_SECONDS.get().unwrap();
    while now < target {
        now = (now + 40).min(target);
        IDLE_BOOT_SECONDS.set(Some(now));
        hub.authenticate(id).unwrap();
        hub.poll();
    }
}

#[test]
fn idle_polls_drop_expired_payloads_and_empty_map_capacity_without_new_submission() {
    let (mut hub, id) = idle_pairing();
    let args = Map::new();
    let cache = hub.submissions().unwrap();
    let issued = cache.time().unwrap();
    let mut charged = 0;
    for nonce in 0..8 {
        let request_key = key(cache.scope(), issued, nonce);
        let accepted = ticket(cache, issued, &request_key, "exec", &args);
        let reply = json!({"id": format!("receipt-{nonce}"), "status": "accepted"});
        charged += ENTRY_BYTES + serde_json::to_vec(&reply).unwrap().len();
        cache.remember(accepted, &reply);
    }
    let capacity = cache.replies.capacity();
    assert!(capacity >= 8);
    assert_eq!(usage(cache), (8, charged, 0));

    // The cache uses Unix-anchor seconds, while Hub sees only 299 elapsed seconds.
    poll_until(&mut hub, &id, 399);
    let cache = hub.submissions().unwrap();
    assert_eq!(cache.time(), Some(issued + WINDOW_SECONDS - 1));
    assert_eq!(cache.replies.len(), 8);
    assert_eq!(cache.replies.capacity(), capacity);
    assert_eq!(cache.next_expiry, Some(issued + WINDOW_SECONDS));
    assert_eq!(usage(cache), (8, charged, 0));

    poll_until(&mut hub, &id, 400);
    let cache = hub.submissions().unwrap();
    assert!(cache.replies.is_empty());
    assert_eq!(cache.replies.capacity(), 0);
    assert_eq!(cache.next_expiry, None);
    assert_eq!(usage(cache), (0, 0, 0));
    assert_eq!(cache.scope(), "idle-scope");
    assert_eq!(hub.app_tool_session(), Some(id.as_str()));
    assert!(hub.connected());
    assert!(hub.permits("android"));
    assert_eq!(hub.process_modes(), &[String::from("android")]);

    poll_until(&mut hub, &id, 440);
    let cache = hub.submissions().unwrap();
    assert_eq!(cache.replies.capacity(), 0);
    assert_eq!(usage(cache), (0, 0, 0));
}

#[test]
fn idle_sweep_preserves_live_reply_and_inflight_budget_through_completion() {
    let (mut hub, id) = idle_pairing();
    let args = Map::new();
    let cache = hub.submissions().unwrap();
    let issued = cache.time().unwrap();
    let expired_key = key(cache.scope(), issued, 1);
    let completed = ticket(cache, issued, &expired_key, "exec", &args);
    cache.remember(completed, &json!({"id": "expired"}));
    let pending_key = key(cache.scope(), issued, 2);
    let pending = ticket(cache, issued, &pending_key, "exec", &args);

    poll_until(&mut hub, &id, 250);
    let cache = hub.submissions().unwrap();
    let now = cache.time().unwrap();
    let live_key = key(cache.scope(), now, 3);
    let live = ticket(cache, now, &live_key, "exec", &args);
    let reply = json!({"id": "live", "status": "accepted"});
    let live_charge = ENTRY_BYTES + serde_json::to_vec(&reply).unwrap().len();
    cache.remember(live, &reply);
    let capacity = cache.replies.capacity();
    let reservation_charge = ENTRY_BYTES + REPLY_BYTES;

    poll_until(&mut hub, &id, 400);
    let cache = hub.submissions().unwrap();
    assert_eq!(cache.replies.len(), 1);
    assert_eq!(cache.replies.capacity(), capacity); // Do not shrink a partial/live map.
    assert_eq!(cache.next_expiry, Some(now + WINDOW_SECONDS));
    assert_eq!(usage(cache), (2, live_charge + reservation_charge, 1));
    assert!(pending.expires_at <= cache.time().unwrap());
    assert!(cache.usage.lock().unwrap().pending.contains(&pending.key));
    assert!(
        matches!(cache.check(&live_key, "exec", &args), Ok(Admission::Replay(value)) if value == reply)
    );

    // Even an old in-flight ticket remains owned until it completes. Only then is
    // its now-expired completed reply eligible for an ordinary sweep to remove.
    let late_reply = json!({"id": "late-completion"});
    let late_charge = ENTRY_BYTES + serde_json::to_vec(&late_reply).unwrap().len();
    cache.remember(pending, &late_reply);
    assert_eq!(usage(cache), (2, live_charge + late_charge, 0));
    hub.sweep();
    let cache = hub.submissions().unwrap();
    assert_eq!(usage(cache), (1, live_charge, 0));
    assert_eq!(cache.replies.len(), 1);
    assert_eq!(cache.replies.capacity(), capacity);
    assert!(
        matches!(cache.check(&live_key, "exec", &args), Ok(Admission::Replay(value)) if value == reply)
    );
    assert_eq!(hub.app_tool_session(), Some(id.as_str()));
    hub.authenticate(&id).unwrap();
}

#[test]
fn unavailable_clock_preserves_completed_payloads_and_pending_reservations() {
    let mut cache = idle_cache();
    let args = Map::new();
    let issued = cache.time().unwrap();
    let completed_key = key(cache.scope(), issued, 1);
    let completed = ticket(&mut cache, issued, &completed_key, "exec", &args);
    cache.remember(completed, &json!({"id": "retained"}));
    let pending_key = key(cache.scope(), issued, 2);
    let pending = ticket(&mut cache, issued, &pending_key, "exec", &args);
    let before = usage(&cache);
    let capacity = cache.replies.capacity();
    let reply = cache.replies.values().next().unwrap().reply.to_vec();

    // Neither a missing clock nor a backward boot reading establishes expiry.
    for unavailable in [None, Some(99)] {
        IDLE_BOOT_SECONDS.set(unavailable);
        assert_eq!(cache.time(), None);
        cache.prune_expired();
        assert_eq!(cache.replies.len(), 1);
        assert_eq!(cache.replies.capacity(), capacity);
        assert_eq!(
            cache.replies.values().next().unwrap().reply.as_ref(),
            reply.as_slice()
        );
        assert_eq!(cache.next_expiry, Some(issued + WINDOW_SECONDS));
        assert_eq!(usage(&cache), before);
    }

    IDLE_BOOT_SECONDS.set(Some(400));
    cache.prune_expired();
    assert!(cache.replies.is_empty());
    assert_eq!(cache.replies.capacity(), 0);
    assert_eq!(usage(&cache), (1, ENTRY_BYTES + REPLY_BYTES, 1));
    drop(pending);
    assert_eq!(usage(&cache), (0, 0, 0));
}
