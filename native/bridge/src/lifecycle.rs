#[cfg(target_os = "android")]
mod android {
    use jni_sys::{JNIEnv, jboolean, jclass, jstring};
    use std::{
        sync::{Mutex, mpsc},
        thread,
    };
    use tokio::{net::TcpListener, sync::oneshot};
    struct Running {
        stop: oneshot::Sender<()>,
        thread: thread::JoinHandle<()>,
    }
    static RUNNING: Mutex<Option<Running>> = Mutex::new(None);
    unsafe fn key(env: *mut JNIEnv, value: jstring) -> Option<String> {
        if env.is_null() || value.is_null() {
            return None;
        }
        let table = unsafe { &**env };
        if unsafe { (table.GetStringLength?)(env, value) } != 64 {
            return None;
        }
        let mut units = [0u16; 64];
        unsafe {
            (table.GetStringRegion?)(env, value, 0, 64, units.as_mut_ptr());
        }
        String::from_utf16(&units)
            .ok()
            .filter(|s| crate::valid_token(s))
    }
    #[unsafe(no_mangle)]
    pub unsafe extern "system" fn Java_dev_aicore_app_phone_PhoneBridgeNative_start(
        env: *mut JNIEnv,
        _: jclass,
        mcp: jstring,
        pair: jstring,
    ) -> jboolean {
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
        let (stop, done) = oneshot::channel();
        let (ready, ack) = mpsc::sync_channel(1);
        let thread = thread::Builder::new()
            .name("phone-bridge".into())
            .spawn(move || {
                let Ok(rt) = tokio::runtime::Builder::new_current_thread()
                    .enable_all()
                    .build()
                else {
                    return;
                };
                rt.block_on(async move {
                    let (Ok(m), Ok(p)) = (
                        TcpListener::bind("127.0.0.1:8766").await,
                        TcpListener::bind("127.0.0.1:8765").await,
                    ) else {
                        return;
                    };
                    if ready.send(()).is_err() {
                        return;
                    }
                    tokio::select! {_=crate::serve(m,p,mcp,pair)=>{},_=done=>{}}
                });
            });
        let Ok(thread) = thread else {
            return 0;
        };
        if ack.recv().is_err() {
            let _ = thread.join();
            return 0;
        }
        *guard = Some(Running { stop, thread });
        1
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
