/// JNI accepts signed Java ints. Validate before narrowing, and never accept a host address.
#[cfg(any(target_os = "android", test))]
fn listener_addresses(
    mcp_port: i32,
    pair_port: i32,
) -> Option<(std::net::SocketAddrV4, std::net::SocketAddrV4)> {
    use std::net::{Ipv4Addr, SocketAddrV4};
    if !(1024..=65535).contains(&mcp_port)
        || !(1024..=65535).contains(&pair_port)
        || mcp_port == pair_port
    {
        return None;
    }
    Some((
        SocketAddrV4::new(Ipv4Addr::LOCALHOST, mcp_port as u16),
        SocketAddrV4::new(Ipv4Addr::LOCALHOST, pair_port as u16),
    ))
}

#[cfg(any(target_os = "android", test))]
mod android {
    use crate::app_tools::{
        AppTools, FileSnapshotAuthority, FileSnapshotRetirement, TopicDispatcher,
    };
    use jni_sys::{JNIEnv, jboolean, jclass, jint, jstring};
    use std::{
        path::PathBuf,
        sync::{Arc, Mutex, mpsc},
        thread,
    };
    use tokio::{net::TcpListener, sync::oneshot};
    struct Running {
        stop: oneshot::Sender<()>,
        thread: thread::JoinHandle<()>,
        app_tools: Option<Arc<AppTools>>,
    }
    static RUNNING: Mutex<Option<Running>> = Mutex::new(None);

    #[unsafe(no_mangle)]
    pub unsafe extern "system" fn Java_dev_aicore_app_phone_PhoneBridgeNative_withToolDataLock(
        env: *mut JNIEnv,
        _: jclass,
        action: jni_sys::jobject,
    ) -> jboolean {
        if env.is_null() || action.is_null() {
            return 0;
        }
        let table = unsafe { &**env };
        let (Some(get_class), Some(get_method), Some(call)) = (
            table.GetObjectClass,
            table.GetMethodID,
            table.CallVoidMethodA,
        ) else {
            return 0;
        };
        let class = unsafe { get_class(env, action) };
        if class.is_null() {
            return 0;
        }
        let run = unsafe { get_method(env, class, c"run".as_ptr(), c"()V".as_ptr()) };
        if run.is_null() {
            return 0;
        }
        crate::app_tools::with_exclusive_tool_data(|| unsafe {
            call(env, action, run, std::ptr::null());
        });
        1
    }

    pub(crate) unsafe fn java_string(
        env: *mut JNIEnv,
        value: jstring,
        limit: i32,
    ) -> Option<String> {
        if env.is_null() || value.is_null() {
            return None;
        }
        let table = unsafe { &**env };
        let count = unsafe { (table.GetStringLength?)(env, value) };
        if !(0..=limit).contains(&count) {
            return None;
        }
        let mut units = vec![0u16; count as usize];
        unsafe { (table.GetStringRegion?)(env, value, 0, count, units.as_mut_ptr()) };
        String::from_utf16(&units).ok()
    }

    unsafe fn key(env: *mut JNIEnv, value: jstring) -> Option<String> {
        unsafe { java_string(env, value, 64) }.filter(|s| crate::valid_token(s))
    }
    #[unsafe(no_mangle)]
    pub unsafe extern "system" fn Java_dev_aicore_app_phone_PhoneBridgeNative_start(
        env: *mut JNIEnv,
        _: jclass,
        mcp: jstring,
        pair: jstring,
        files_dir: jstring,
        topics_bridge: jclass,
        mcp_port: jint,
        pair_port: jint,
    ) -> jboolean {
        unsafe {
            start_with_auth(
                env,
                mcp,
                pair,
                files_dir,
                topics_bridge,
                mcp_port,
                pair_port,
                crate::bridge_auth::BridgeAuthConfig::Static {},
            )
        }
    }

    #[unsafe(no_mangle)]
    pub unsafe extern "system" fn Java_dev_aicore_app_phone_PhoneBridgeNative_startWithAuth(
        env: *mut JNIEnv,
        _: jclass,
        mcp: jstring,
        pair: jstring,
        files_dir: jstring,
        topics_bridge: jclass,
        mcp_port: jint,
        pair_port: jint,
        auth_json: jstring,
    ) -> jboolean {
        let Some(json) = (unsafe { java_string(env, auth_json, 16 * 1024) }) else {
            return 0;
        };
        let Ok(auth) = crate::bridge_auth::BridgeAuthConfig::from_json(&json) else {
            return 0;
        };
        unsafe {
            start_with_auth(
                env,
                mcp,
                pair,
                files_dir,
                topics_bridge,
                mcp_port,
                pair_port,
                auth,
            )
        }
    }

    unsafe fn start_with_auth(
        env: *mut JNIEnv,
        mcp: jstring,
        pair: jstring,
        files_dir: jstring,
        topics_bridge: jclass,
        mcp_port: jint,
        pair_port: jint,
        auth: crate::bridge_auth::BridgeAuthConfig,
    ) -> jboolean {
        let Some((mcp_address, pair_address)) = super::listener_addresses(mcp_port, pair_port)
        else {
            return 0;
        };
        let (Some(mcp), Some(pair)) = (unsafe { key(env, mcp) }, unsafe { key(env, pair) }) else {
            return 0;
        };
        if pair == mcp {
            return 0;
        }
        let Ok(mut guard) = RUNNING.lock() else {
            return 0;
        };
        if guard.is_some() {
            return 0;
        }
        let files_dir = unsafe { java_string(env, files_dir, 4096) }.map(PathBuf::from);
        let app_bridge = files_dir
            .as_ref()
            .and_then(|_| unsafe { crate::android_topics::AndroidTopics::open(env, topics_bridge) })
            .map(Arc::new);
        let topics: Option<Arc<TopicDispatcher>> = app_bridge.clone().map(|bridge| {
            Arc::new(move |actor: &str, args: &serde_json::Value| bridge.call(actor, args))
                as Arc<_>
        });
        let file_bridge = app_bridge.filter(|bridge| bridge.supports_file_snapshots());
        let snapshot_retirement: Option<Arc<FileSnapshotRetirement>> = file_bridge
            .clone()
            .map(|bridge| Arc::new(move |id: &str| bridge.retire_file(id)) as Arc<_>);
        let snapshot_authority: Option<Arc<FileSnapshotAuthority>> = file_bridge.map(|bridge| {
            Arc::new(move |id: &str, target: &str, uid| bridge.authorize_file(id, target, uid))
                as Arc<_>
        });
        let app_tools = files_dir
            .and_then(|files| AppTools::open(files, topics))
            .map(|mut app| {
                app.snapshot_authority = snapshot_authority;
                app.snapshot_retirement = snapshot_retirement;
                Arc::new(app)
            });
        let listener_tools = app_tools.clone();
        let (stop, done) = oneshot::channel();
        let (ready, ack) = mpsc::sync_channel(1);
        let thread = thread::Builder::new()
            .name("phone-bridge".into())
            .spawn(move || {
                // Validate and acquire the durable OAuth store before reporting readiness.
                // Any failure closes the acknowledgement channel; no listener is exposed.
                let Ok(oauth) = auth.prepare(&mcp) else {
                    return;
                };
                let Ok(rt) = tokio::runtime::Builder::new_current_thread()
                    .enable_all()
                    .build()
                else {
                    return;
                };
                if let Some(app) = &listener_tools {
                    app.prepare_storage();
                }
                rt.block_on(async move {
                    let (Ok(m), Ok(p)) = (
                        TcpListener::bind(mcp_address).await,
                        TcpListener::bind(pair_address).await,
                    ) else {
                        return;
                    };
                    if ready.send(()).is_err() {
                        return;
                    }
                    tokio::select! {_=crate::serve_with_app_tools_and_auth(m,p,mcp,pair,listener_tools,oauth)=>{},_=done=>{}}
                });
            });
        let Ok(thread) = thread else {
            return 0;
        };
        if ack.recv().is_err() {
            let _ = thread.join();
            return 0;
        }
        *guard = Some(Running {
            stop,
            thread,
            app_tools,
        });
        1
    }
    #[unsafe(no_mangle)]
    pub extern "system" fn Java_dev_aicore_app_phone_PhoneBridgeNative_prepareAppStorage(
        _: *mut JNIEnv,
        _: jclass,
    ) {
        let app = RUNNING.lock().ok().and_then(|guard| {
            guard
                .as_ref()
                .filter(|r| !r.thread.is_finished())?
                .app_tools
                .clone()
        });
        if let Some(app) = app {
            app.prepare_storage();
        }
    }

    #[unsafe(no_mangle)]
    pub extern "system" fn Java_dev_aicore_app_phone_PhoneBridgeNative_isRunning(
        _: *mut JNIEnv,
        _: jclass,
    ) -> jboolean {
        u8::from(
            RUNNING
                .lock()
                .is_ok_and(|guard| guard.as_ref().is_some_and(|r| !r.thread.is_finished())),
        )
    }
    #[unsafe(no_mangle)]
    pub extern "system" fn Java_dev_aicore_app_phone_PhoneBridgeNative_stop(
        _: *mut JNIEnv,
        _: jclass,
    ) {
        if let Ok(mut guard) = RUNNING.lock() {
            if let Some(r) = guard.take() {
                let _ = r.stop.send(());
                let _ = r.thread.join();
            }
        }
    }
}

#[cfg(any(target_os = "android", test))]
pub(crate) use android::java_string;

#[cfg(test)]
mod endpoint_tests {
    use super::listener_addresses;
    use std::net::Ipv4Addr;

    #[test]
    fn production_and_qa_addresses_are_distinct_ipv4_loopback() {
        let production = listener_addresses(8766, 8765).unwrap();
        let qa = listener_addresses(18766, 18765).unwrap();
        assert_eq!((production.0.port(), production.1.port()), (8766, 8765));
        assert_eq!((qa.0.port(), qa.1.port()), (18766, 18765));
        for address in [production.0, production.1, qa.0, qa.1] {
            assert_eq!(address.ip(), &Ipv4Addr::LOCALHOST);
        }
    }

    #[test]
    fn rejects_invalid_java_ports_before_narrowing() {
        for invalid in [i32::MIN, -1, 0, 1, 1023, 65536, 65536 + 18765, i32::MAX] {
            assert!(listener_addresses(invalid, 18765).is_none());
            assert!(listener_addresses(18766, invalid).is_none());
        }
        for same in [1024, 8765, 18765, 65535] {
            assert!(listener_addresses(same, same).is_none());
        }
    }

    #[test]
    fn accepts_both_unprivileged_port_boundaries_without_swapping() {
        let (mcp, pair) = listener_addresses(1024, 65535).unwrap();
        assert_eq!(mcp.port(), 1024);
        assert_eq!(pair.port(), 65535);
    }
}
