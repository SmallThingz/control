//! Brave's filter engine is shared by WebView interception threads. Compile replacements
//! outside the lock and keep the previous snapshot usable on read or parse failure.
use adblock::{
    Engine,
    lists::{FilterSet, ParseOptions, parse_filter},
    request::Request,
};
use jni_sys::{JNIEnv, jboolean, jobject, jstring};
use std::{
    fs::File,
    io::Read,
    panic::catch_unwind,
    ptr,
    sync::{Arc, RwLock},
};

static ACTIVE: RwLock<Option<Arc<Engine>>> = RwLock::new(None);
const MAX_BYTES: u64 = 64 * 1024 * 1024;

fn compile(paths: &str) -> Option<Engine> {
    if paths.is_empty() || paths.lines().count() > 128 {
        return None;
    }
    let mut remaining = MAX_BYTES;
    let mut filters = FilterSet::new(false);
    for path in paths.lines() {
        let file = File::open(path).ok()?;
        if !file.metadata().ok()?.is_file() {
            return None;
        }
        let mut list = String::new();
        file.take(remaining + 1).read_to_string(&mut list).ok()?;
        remaining = remaining.checked_sub(list.len() as u64)?;
        if list.starts_with('\u{feff}') {
            list.remove(0);
        }
        let options = ParseOptions::default();
        if list.contains('\0')
            || list.trim_start().starts_with('<')
            || !list
                .lines()
                .any(|line| parse_filter(line, false, options).is_ok())
        {
            return None;
        }
        filters.add_filter_list(list, options);
    }
    Some(Engine::new_with_filter_set(filters))
}

fn install(paths: &str) -> Option<()> {
    let engine = Arc::new(compile(paths)?);
    let previous = ACTIVE.write().ok()?.replace(engine);
    drop(previous);
    Some(())
}

fn active() -> Option<Arc<Engine>> {
    ACTIVE.read().ok()?.clone()
}

fn blocked(engine: &Engine, url: &str, source: &str, kind: &str, method: &str) -> bool {
    Request::new(url, source, kind, method)
        .is_ok_and(|request| engine.check_network_request(&request).should_block())
}

fn cosmetics(engine: &Engine, url: &str, classes: &str, ids: &str) -> String {
    let resources = engine.url_cosmetic_resources(url);
    let mut selectors = resources.hide_selectors;
    if !resources.generichide {
        selectors.extend(engine.hidden_class_id_selectors(
            classes.lines(),
            ids.lines(),
            &resources.exceptions,
        ));
    }
    // Only expose plain CSS selectors. No redirects, scriptlets or procedural actions.
    let mut output = String::new();
    for selector in selectors {
        if selector.contains(['\n', '\r', '\0', '{', '}', '<']) || selector.len() > 4096 {
            continue;
        }
        if output.len() + selector.len() > 512 * 1024 {
            break;
        }
        output.push_str(&selector);
        output.push('\n');
    }
    output
}

// Use UTF-16 regions rather than treating JNI's modified UTF-8 as standard UTF-8.
unsafe fn string(env: *mut JNIEnv, value: jstring, max: i32) -> Option<String> {
    if env.is_null() || value.is_null() {
        return None;
    }
    let api = unsafe { &**env };
    let n = unsafe { (api.GetStringLength?)(env, value) };
    if !(0..=max).contains(&n) {
        return None;
    }
    let mut buf = vec![0u16; n as usize];
    if n > 0 {
        unsafe { (api.GetStringRegion?)(env, value, 0, n, buf.as_mut_ptr()) };
    }
    String::from_utf16(&buf).ok()
}

#[unsafe(no_mangle)]
pub unsafe extern "system" fn Java_dev_aicore_app_phone_browser_BrowserFilterEngine_nativeLoad(
    env: *mut JNIEnv,
    _: jobject,
    paths: jstring,
) -> jboolean {
    catch_unwind(|| install(&unsafe { string(env, paths, 65536) }?))
        .ok()
        .flatten()
        .is_some()
        .into()
}

#[unsafe(no_mangle)]
pub unsafe extern "system" fn Java_dev_aicore_app_phone_browser_BrowserFilterEngine_nativeMatches(
    env: *mut JNIEnv,
    _: jobject,
    url: jstring,
    source: jstring,
    kind: jstring,
    method: jstring,
) -> jboolean {
    catch_unwind(|| {
        let engine = active()?;
        let url = unsafe { string(env, url, 65536) }?;
        let source = unsafe { string(env, source, 65536) }?;
        let kind = unsafe { string(env, kind, 64) }?;
        let method = unsafe { string(env, method, 32) }?;
        Some(blocked(&engine, &url, &source, &kind, &method))
    })
    .ok()
    .flatten()
    .unwrap_or(false)
    .into()
}

#[unsafe(no_mangle)]
pub unsafe extern "system" fn Java_dev_aicore_app_phone_browser_BrowserFilterEngine_nativeSelectors(
    env: *mut JNIEnv,
    _: jobject,
    url: jstring,
    classes: jstring,
    ids: jstring,
) -> jstring {
    catch_unwind(|| {
        let engine = active()?;
        let url = unsafe { string(env, url, 65536) }?;
        let classes = unsafe { string(env, classes, 262144) }?;
        let ids = unsafe { string(env, ids, 262144) }?;
        let result = cosmetics(&engine, &url, &classes, &ids);
        if result.is_empty() {
            return None;
        }
        let units: Vec<u16> = result.encode_utf16().collect();
        Some(unsafe { ((**env).NewString?)(env, units.as_ptr(), units.len() as i32) })
    })
    .ok()
    .flatten()
    .unwrap_or(ptr::null_mut())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn multi_list_rules_exceptions_and_atomic_reload() {
        let dir = tempfile::tempdir().unwrap();
        let first = dir.path().join("広告.txt");
        let second = dir.path().join("exceptions.txt");
        std::fs::write(&first, "||ads.test^$script,third-party\n||pop.test^$popup\nsite.test##.banner\n##.sponsor\n###cover\n").unwrap();
        std::fs::write(&second, "@@||ads.test/ok.js$script\nsite.test#@#.sponsor\n").unwrap();
        let paths = format!("{}\n{}", first.display(), second.display());
        install(&paths).unwrap();
        let source = "https://site.test/";
        let engine = active().unwrap();
        assert!(blocked(
            &engine,
            "https://ads.test/ad.js",
            source,
            "script",
            "GET"
        ));
        assert!(!blocked(
            &engine,
            "https://ads.test/ok.js",
            source,
            "script",
            "GET"
        ));
        assert!(!blocked(
            &engine,
            "https://ads.test/ad.js",
            source,
            "image",
            "GET"
        ));
        assert!(!blocked(
            &engine,
            "https://ads.test/ad.js",
            "https://ads.test/",
            "script",
            "GET"
        ));
        assert!(blocked(
            &engine,
            "https://pop.test/",
            source,
            "popup",
            "GET"
        ));
        let css = cosmetics(&engine, source, "sponsor", "cover");
        assert!(css.lines().any(|s| s == ".banner"));
        assert!(css.lines().any(|s| s == "#cover"));
        assert!(!css.contains(".sponsor"));
        std::fs::write(&second, "<html>error</html>").unwrap();
        assert!(install(&paths).is_none());
        assert!(Arc::ptr_eq(&engine, &active().unwrap()));
        std::fs::remove_file(&first).unwrap();
        assert!(install(&paths).is_none());
    }
}
