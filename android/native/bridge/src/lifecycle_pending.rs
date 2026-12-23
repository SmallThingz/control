// Private JNI lease operations share the exact existing listener ownership slot.
use super::*;
use jni_sys::jlong;

unsafe fn output(env: *mut JNIEnv, value: &str) -> jstring {
    if env.is_null() { return std::ptr::null_mut(); }
    let Some(new_string) = (unsafe { &**env }).NewString else { return std::ptr::null_mut(); };
    let units: Vec<u16> = value.encode_utf16().collect();
    let Ok(length) = i32::try_from(units.len()) else { return std::ptr::null_mut(); };
    unsafe { new_string(env, units.as_ptr(), length) }
}
fn owned_gate(lease: &str, generation: i64) -> Option<Arc<PendingOAuthGate>> {
    let guard = RUNNING.lock().ok()?;
    let running = guard.as_ref()?;
    if running.thread.is_finished() { return None; }
    running.gate.as_ref().filter(|gate| gate.matches(lease, generation)).cloned()
}

#[unsafe(no_mangle)]
pub unsafe extern "system" fn Java_dev_aicore_app_phone_PhoneBridgeNative_beginPendingOAuth(
    env: *mut JNIEnv, _: jclass, mcp: jstring, pair: jstring, files: jstring,
    topics: jclass, mcp_port: jint, pair_port: jint, config: jstring,
) -> jstring {
    let Some(config) = (unsafe { java_string(env, config, 16384) }) else { return std::ptr::null_mut(); };
    let Ok(config) = serde_json::from_str::<PendingConfig>(&config) else { return std::ptr::null_mut(); };
    let Some(Some(gate)) = (unsafe { start_listener(env, mcp, pair, files, topics, mcp_port, pair_port, Startup::Pending(config)) })
        else { return std::ptr::null_mut(); };
    let receipt = serde_json::to_string(&gate.lease()).expect("serializable lease");
    let result = unsafe { output(env, &receipt) };
    if result.is_null() {
        // JNI allocation failure must not strand a listener without its owner receipt.
        let lease = gate.lease();
        stop_owned(&lease.native_lease, lease.generation);
    }
    result
}

#[unsafe(no_mangle)]
pub unsafe extern "system" fn Java_dev_aicore_app_phone_PhoneBridgeNative_activatePendingOAuth(
    env: *mut JNIEnv, _: jclass, lease: jstring, generation: jlong, origin: jstring,
) -> jint {
    use crate::pending_oauth::Activation;
    let Some(lease) = (unsafe { java_string(env, lease, 128) }) else { return Activation::Stale as jint; };
    let Some(gate) = owned_gate(&lease, generation) else { return Activation::Stale as jint; };
    // Malformed/oversized input consumes the one-shot activation as invalid.
    let origin = (unsafe { java_string(env, origin, 2048) }).unwrap_or_default();
    gate.activate(&lease, generation, &origin) as jint
}
#[unsafe(no_mangle)]
pub unsafe extern "system" fn Java_dev_aicore_app_phone_PhoneBridgeNative_closeOAuthGate(
    env: *mut JNIEnv, _: jclass, lease: jstring, generation: jlong,
) -> jboolean {
    let Some(lease) = (unsafe { java_string(env, lease, 128) }) else { return 0; };
    // Release RUNNING before revocation: no filesystem prepare or app work under it.
    u8::from(owned_gate(&lease, generation).is_some_and(|gate| gate.close(&lease, generation)))
}
fn stop_owned(lease: &str, generation: i64) -> bool {
    let Ok(mut guard) = RUNNING.lock() else { return false; };
    if !guard.as_ref().and_then(|r| r.gate.as_ref()).is_some_and(|g| g.matches(lease, generation)) { return false; }
    // Keep the slot reserved through join. Wrong/stale stop can never select a replacement.
    stop_running(guard.take().unwrap());
    true
}
#[unsafe(no_mangle)]
pub unsafe extern "system" fn Java_dev_aicore_app_phone_PhoneBridgeNative_stopOwnedListener(
    env: *mut JNIEnv, _: jclass, lease: jstring, generation: jlong,
) -> jboolean {
    let Some(lease) = (unsafe { java_string(env, lease, 128) }) else { return 0; };
    u8::from(stop_owned(&lease, generation))
}
#[unsafe(no_mangle)]
pub unsafe extern "system" fn Java_dev_aicore_app_phone_PhoneBridgeNative_pendingOAuthConsents(
    env: *mut JNIEnv, _: jclass, lease: jstring, generation: jlong, session: jstring,
) -> jstring {
    let (Some(lease), Some(session)) = (unsafe { java_string(env, lease, 128) }, unsafe { java_string(env, session, 128) })
        else { return std::ptr::null_mut(); };
    let Some(oauth) = owned_gate(&lease, generation).and_then(|g| g.oauth(&lease, generation)) else { return std::ptr::null_mut(); };
    let requests = serde_json::to_string(&oauth.consent_requests(&session)).expect("serializable consent");
    unsafe { output(env, &requests) }
}
#[unsafe(no_mangle)]
pub unsafe extern "system" fn Java_dev_aicore_app_phone_PhoneBridgeNative_decideOAuthConsent(
    env: *mut JNIEnv, _: jclass, lease: jstring, generation: jlong, session: jstring,
    transaction: jstring, capability: jstring, allow: jboolean,
) -> jboolean {
    let (Some(lease), Some(session), Some(transaction), Some(capability)) = (
        unsafe { java_string(env, lease, 128) }, unsafe { java_string(env, session, 128) },
        unsafe { java_string(env, transaction, 128) }, unsafe { java_string(env, capability, 128) },
    ) else { return 0; };
    if allow > 1 { return 0; }
    u8::from(owned_gate(&lease, generation).and_then(|g| g.oauth(&lease, generation))
        .is_some_and(|oauth| oauth.decide_consent(&session, &transaction, &capability, allow == 1)))
}

#[cfg(test)]
mod tests {
    use super::*;

    fn inert_owner(gate: Arc<PendingOAuthGate>) -> (Running, std::sync::mpsc::Receiver<()>) {
        let (stop, done) = oneshot::channel();
        let (exited, observed) = std::sync::mpsc::channel();
        let thread = std::thread::spawn(move || {
            let _ = done.blocking_recv();
            exited.send(()).unwrap();
        });
        (Running { stop, thread, app_tools: None, gate: Some(gate) }, observed)
    }

    #[test]
    fn native_owned_stop_joins_only_matching_generation_and_never_replacement() {
        // No sockets, Tokio runtime, Android, child process or network operation.
        let (_first_files, first) = crate::pending_oauth::tests::fixture();
        let (_next_files, next) = crate::pending_oauth::tests::fixture();
        let first_lease = first.lease();
        let next_lease = next.lease();
        let (first_running, first_exit) = inert_owner(first.clone());
        {
            let mut slot = RUNNING.lock().unwrap();
            assert!(slot.is_none());
            *slot = Some(first_running);
        }
        assert!(!stop_owned(&first_lease.native_lease, first_lease.generation + 1));
        assert!(first_exit.try_recv().is_err());
        assert!(first.authority.is_alive());
        assert!(stop_owned(&first_lease.native_lease, first_lease.generation));
        first_exit.recv().unwrap();
        assert!(!first.authority.is_alive());
        let (next_running, next_exit) = inert_owner(next.clone());
        *RUNNING.lock().unwrap() = Some(next_running);
        assert!(!stop_owned(&first_lease.native_lease, first_lease.generation));
        assert!(next_exit.try_recv().is_err());
        assert!(next.authority.is_alive());
        assert!(owned_gate(&next_lease.native_lease, next_lease.generation).is_some());
        assert!(stop_owned(&next_lease.native_lease, next_lease.generation));
        next_exit.recv().unwrap();
        assert!(RUNNING.lock().unwrap().is_none());
    }
}
