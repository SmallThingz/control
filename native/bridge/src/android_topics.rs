use crate::lifecycle::java_string;
use jni_sys::{JNI_EDETACHED, JNI_OK, JNI_VERSION_1_6, JNIEnv, JavaVM, jclass, jmethodID, jvalue};
use serde_json::Value;
use std::{ffi::c_void, ptr::null_mut};

pub(crate) struct AndroidTopics {
    vm: *mut JavaVM,
    class: jclass,
    dispatch: jmethodID,
    authorize_file: jmethodID,
    retire_file: jmethodID,
}

// The VM handle, global class reference and method ID are shared JNI handles.
// Every call gets its own thread-local JNIEnv.
unsafe impl Send for AndroidTopics {}
unsafe impl Sync for AndroidTopics {}

struct Attached {
    vm: *mut JavaVM,
    env: *mut JNIEnv,
    detach: bool,
}

impl Attached {
    fn get(vm: *mut JavaVM) -> Option<Self> {
        let invoke = unsafe { &**vm };
        let mut env: *mut c_void = null_mut();
        let detach = match unsafe { (invoke.GetEnv?)(vm, &mut env, JNI_VERSION_1_6) } {
            JNI_OK => false,
            JNI_EDETACHED => {
                if unsafe { (invoke.AttachCurrentThread?)(vm, &mut env, null_mut()) } != JNI_OK {
                    return None;
                }
                true
            }
            _ => return None,
        };
        let attached = Self {
            vm,
            env: env.cast(),
            detach,
        };
        (!attached.env.is_null()).then_some(attached)
    }
}

impl Drop for Attached {
    fn drop(&mut self) {
        if self.detach {
            if let Some(detach) = unsafe { (**self.vm).DetachCurrentThread } {
                unsafe { detach(self.vm) };
            }
        }
    }
}

impl AndroidTopics {
    pub(crate) unsafe fn open(env: *mut JNIEnv, class: jclass) -> Option<Self> {
        if env.is_null() || class.is_null() {
            return None;
        }
        let table = unsafe { &**env };
        let mut vm: *mut JavaVM = null_mut();
        if unsafe { (table.GetJavaVM?)(env, &mut vm) } != JNI_OK || vm.is_null() {
            return None;
        }
        let dispatch = unsafe {
            (table.GetStaticMethodID?)(
                env,
                class,
                c"dispatchTopics".as_ptr(),
                c"(Ljava/lang/String;Ljava/lang/String;)Ljava/lang/String;".as_ptr(),
            )
        };
        if dispatch.is_null() {
            unsafe { clear_exception(env) };
            return None;
        }
        let authorize_file = unsafe {
            (table.GetStaticMethodID?)(
                env,
                class,
                c"authorizeFileSnapshot".as_ptr(),
                c"(Ljava/lang/String;Ljava/lang/String;I)Z".as_ptr(),
            )
        };
        if authorize_file.is_null() {
            unsafe { clear_exception(env) };
        }
        let retire_file = unsafe {
            (table.GetStaticMethodID?)(
                env,
                class,
                c"retireFileSnapshot".as_ptr(),
                c"(Ljava/lang/String;)V".as_ptr(),
            )
        };
        if retire_file.is_null() {
            unsafe { clear_exception(env) };
        }
        let class = unsafe { (table.NewGlobalRef?)(env, class) };
        if class.is_null() {
            unsafe { clear_exception(env) };
            return None;
        }
        Some(Self {
            vm,
            class,
            dispatch,
            authorize_file,
            retire_file,
        })
    }

    pub(crate) fn supports_file_snapshots(&self) -> bool {
        !self.authorize_file.is_null() && !self.retire_file.is_null()
    }

    pub(crate) fn retire_file(&self, id: &str) {
        if self.retire_file.is_null() {
            return;
        }
        let retire = || -> Option<()> {
            let thread = Attached::get(self.vm)?;
            let env = thread.env;
            let table = unsafe { &**env };
            let push = table.PushLocalFrame?;
            let pop = table.PopLocalFrame?;
            if unsafe { push(env, 1) } != JNI_OK {
                unsafe { clear_exception(env) };
                return None;
            }
            let result = (|| {
                let id = std::ffi::CString::new(id).ok()?;
                let id = unsafe { (table.NewStringUTF?)(env, id.as_ptr()) };
                if id.is_null() {
                    return None;
                }
                let argv = [jvalue { l: id }];
                unsafe {
                    (table.CallStaticVoidMethodA?)(
                        env,
                        self.class,
                        self.retire_file,
                        argv.as_ptr(),
                    );
                }
                Some(())
            })();
            let failed = unsafe { clear_exception(env) };
            unsafe { pop(env, null_mut()) };
            if failed { None } else { result }
        };
        let _ = retire();
    }

    pub(crate) fn authorize_file(&self, id: &str, target: &str, uid: u32) -> bool {
        if self.authorize_file.is_null() {
            return false;
        }
        let check = || -> Option<bool> {
            let thread = Attached::get(self.vm)?;
            let env = thread.env;
            let table = unsafe { &**env };
            let push = table.PushLocalFrame?;
            let pop = table.PopLocalFrame?;
            if unsafe { push(env, 3) } != JNI_OK {
                unsafe { clear_exception(env) };
                return None;
            }
            let result = (|| {
                let new_string = table.NewStringUTF?;
                let id = std::ffi::CString::new(id).ok()?;
                let target = std::ffi::CString::new(target).ok()?;
                let id = unsafe { new_string(env, id.as_ptr()) };
                if id.is_null() {
                    return None;
                }
                let target = unsafe { new_string(env, target.as_ptr()) };
                if target.is_null() {
                    return None;
                }
                let argv = [
                    jvalue { l: id },
                    jvalue { l: target },
                    jvalue {
                        i: uid.try_into().ok()?,
                    },
                ];
                let granted = unsafe {
                    (table.CallStaticBooleanMethodA?)(
                        env,
                        self.class,
                        self.authorize_file,
                        argv.as_ptr(),
                    )
                };
                Some(granted != 0)
            })();
            let failed = unsafe { clear_exception(env) };
            unsafe { pop(env, null_mut()) };
            if failed { None } else { result }
        };
        check().unwrap_or(false)
    }

    pub(crate) fn call(&self, actor: &str, args: &Value) -> Result<Value, String> {
        let unavailable = || "Messaging is unavailable.".to_owned();
        let thread = Attached::get(self.vm).ok_or_else(unavailable)?;
        let env = thread.env;
        let table = unsafe { &**env };
        let push = table.PushLocalFrame.ok_or_else(unavailable)?;
        let pop = table.PopLocalFrame.ok_or_else(unavailable)?;
        if unsafe { push(env, 4) } != JNI_OK {
            unsafe { clear_exception(env) };
            return Err(unavailable());
        }
        let result = (|| {
            let new_string = table.NewString?;
            let actor: Vec<u16> = actor.encode_utf16().collect();
            let args: Vec<u16> = args.to_string().encode_utf16().collect();
            let actor = unsafe { new_string(env, actor.as_ptr(), actor.len().try_into().ok()?) };
            if actor.is_null() {
                return None;
            }
            let args = unsafe { new_string(env, args.as_ptr(), args.len().try_into().ok()?) };
            if args.is_null() {
                return None;
            }
            let argv = [jvalue { l: actor }, jvalue { l: args }];
            let response = unsafe {
                (table.CallStaticObjectMethodA?)(env, self.class, self.dispatch, argv.as_ptr())
            };
            if unsafe { clear_exception(env) } {
                return None;
            }
            let response = unsafe { java_string(env, response, 1_048_576) }?;
            serde_json::from_str(&response).ok()
        })();
        unsafe {
            clear_exception(env);
            pop(env, null_mut());
        }
        result.ok_or_else(unavailable)
    }
}

impl Drop for AndroidTopics {
    fn drop(&mut self) {
        if let Some(thread) = Attached::get(self.vm) {
            if let Some(delete) = unsafe { (**thread.env).DeleteGlobalRef } {
                unsafe { delete(thread.env, self.class) };
            }
        }
    }
}

unsafe fn clear_exception(env: *mut JNIEnv) -> bool {
    let table = unsafe { &**env };
    let has_exception = table
        .ExceptionCheck
        .is_some_and(|check| unsafe { check(env) != 0 });
    if has_exception {
        if let Some(clear) = table.ExceptionClear {
            unsafe { clear(env) };
        }
    }
    has_exception
}
