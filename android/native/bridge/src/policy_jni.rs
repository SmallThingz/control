use jni_sys::{JNIEnv, jboolean, jclass, jstring};

// Protocol identifiers are short ASCII names. Leave URLs and user text in the request decoder.
unsafe fn protocol_name(env: *mut JNIEnv, value: jstring) -> Option<String> {
    if env.is_null() || value.is_null() {
        return None;
    }
    let api = unsafe { &**env };
    let length = unsafe { (api.GetStringLength?)(env, value) };
    let mut units = [0u16; 32];
    if !(1..=units.len() as i32).contains(&length) {
        return None;
    }
    unsafe { (api.GetStringRegion?)(env, value, 0, length, units.as_mut_ptr()) };
    String::from_utf16(&units[..length as usize]).ok()
}

#[unsafe(no_mangle)]
pub unsafe extern "system" fn Java_dev_aicore_app_phone_PhoneNative_allowedAction(
    env: *mut JNIEnv,
    _: jclass,
    target: jstring,
    action: jstring,
) -> jboolean {
    let (Some(target), Some(action)) = (unsafe { protocol_name(env, target) }, unsafe {
        protocol_name(env, action)
    }) else {
        return 0;
    };
    crate::allowed_action(&target, &action).into()
}
