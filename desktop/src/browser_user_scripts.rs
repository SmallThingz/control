use serde_json::Value;
use sha2::{Digest, Sha256};
use std::collections::HashSet;
use std::fmt::Write;

fn hex(byte: u8) -> bool {
    byte.is_ascii_digit() || (b'a'..=b'f').contains(&byte)
}

fn hash(value: &Value, width: usize) -> bool {
    value.as_str().is_some_and(|s| s.len() == width && s.bytes().all(hex))
}

fn script_identity(value: &Value) -> bool {
    value.as_str().and_then(|id| id.strip_prefix("codex-")).is_some_and(|id| id.len() == 40 && id.bytes().all(hex))
}

fn args_for(args: &Value, required: &[&str], optional: &[&str]) -> Result<(), String> {
    let object = args.as_object().ok_or("Expected an arguments object")?;
    for key in required {
        if !object.contains_key(*key) {
            return Err(format!("{key} is required for this operation"));
        }
    }
    for key in object.keys().map(String::as_str) {
        if !matches!(key, "op" | "request_id" | "expected_generation") && !required.contains(&key) && !optional.contains(&key) {
            return Err(format!("{key} is not accepted for this operation"));
        }
    }
    Ok(())
}

fn exact_generation(value: &Value) -> Result<(), String> {
    let Some(value) = value.as_str() else { return Err("Supply the current bridge generation".into()); };
    if value.len() != 36 || !value.bytes().enumerate().all(|(i, b)| if matches!(i, 8|13|18|23) { b == b'-' } else { hex(b) }) {
        return Err("Supply the current bridge generation as a lowercase UUID".into());
    }
    Ok(())
}

fn managed_origin(value: &Value) -> Result<&str, String> {
    let exact = "Expected an exact HTTP or HTTPS origin";
    let origin = value.as_str().ok_or(exact)?;
    let url = url::Url::parse(origin).map_err(|_| exact)?;
    if !matches!(url.scheme(), "http" | "https")
        || !url.host_str().is_some_and(|host| !host.contains(['*', '%']))
        || !url.username().is_empty() || url.password().is_some()
        || url.origin().ascii_serialization() != origin {
        return Err(exact.into());
    }
    Ok(origin)
}

fn catalog_scope(value: &Value) -> Result<&str, String> {
    if value.as_str() == Some("all-websites") {
        return Ok("all-websites");
    }
    managed_origin(value)
}

fn verify_hashes(args: &Value) -> Result<(), String> {
    if !hash(&args["source_sha256"], 64)
        || args.get("script_id").is_some_and(|value| !script_identity(value))
        || args.get("previous_sha256").is_some_and(|value| !hash(value, 64)) {
        return Err("Invalid userscript identity or SHA-256".into());
    }
    Ok(())
}

fn path_name(path: &str) -> bool {
    path.split('/').all(|part| {
        part.as_bytes().first().is_some_and(u8::is_ascii_alphanumeric)
            && part.bytes().all(|byte| byte.is_ascii_alphanumeric() || b"._-".contains(&byte))
    })
}

fn executable(path: &str) -> bool {
    path.ends_with(".js") || (path.ends_with(".ts") && !path.ends_with(".d.ts"))
}

fn js_trim(ch: char) -> bool {
    matches!(ch, '\u{0009}'..='\u{000D}' | '\u{0020}' | '\u{00A0}' | '\u{1680}' | '\u{2000}'..='\u{200A}' |
        '\u{2028}' | '\u{2029}' | '\u{202F}' | '\u{205F}' | '\u{3000}' | '\u{FEFF}')
}

fn package_arguments(args: &Value, origin: &str) -> Result<(), String> {
    let package = args.get("package").ok_or("A managed script package is required")?;
    if package["origin"] != origin {
        return Err("Package scope differs from the approved origin".into());
    }
    for key in ["name", "namespace"] {
        if !package[key].as_str().is_some_and(|s| !s.is_empty() && s.encode_utf16().count() <= 128
            && s.trim_matches(js_trim) == s && !s.chars().any(|c| c.is_ascii_control())) {
            return Err(format!("Invalid userscript {key}"));
        }
    }
    let js = |value: &Value| serde_json::to_string(value).expect("validated JSON serializes");
    let files = package["files"].as_array().ok_or("A package requires local files")?;
    let mut canonical = String::new();
    write!(canonical, "{{\"name\":{},\"namespace\":{},\"origin\":{},\"runAt\":{},\"allFrames\":{},\"entry\":{},\"files\":[",
        js(&package["name"]), js(&package["namespace"]), js(&package["origin"]), js(&package["runAt"]),
        js(&package["allFrames"]), js(&package["entry"])).expect("writing to string");
    let mut seen = HashSet::with_capacity(files.len());
    let mut last_executable = None;
    for (i, file) in files.iter().enumerate() {
        let path = file["path"].as_str().ok_or("File path is required")?;
        if path.len() > 128 || !path_name(path) || !seen.insert(path) {
            return Err("Use unique, relative package paths".into());
        }
        if executable(path) {
            last_executable = Some(path);
        }
        if !file["source"].is_string() {
            return Err("Package source must be text".into());
        }
        if i > 0 { canonical.push(','); }
        write!(canonical, "{{\"path\":{},\"source\":{}}}", js(&file["path"]), js(&file["source"])).expect("writing to string");
    }
    if last_executable.is_none() || last_executable != package["entry"].as_str() {
        return Err("The final executable JavaScript or TypeScript file must be the lifecycle entry".into());
    }
    canonical.push(']');
    if let Some(world) = package.get("world") {
        if world.as_str() != Some("isolated") {
            return Err("Invalid userscript execution world".into());
        }
        canonical.push_str(",\"world\":\"isolated\"");
    }
    canonical.push('}');
    if args["source_sha256"] != format!("{:x}", Sha256::digest(canonical.as_bytes())) {
        return Err("Managed userscript package SHA-256 verification failed".into());
    }
    if let Some(id) = args["script_id"].as_str() {
        let identity = format!("[{},{},{}]", js(&package["origin"]), js(&package["namespace"]), js(&package["name"]));
        let digest = format!("{:x}", Sha256::digest(identity.as_bytes()));
        if id != format!("codex-{}", &digest[..40]) {
            return Err("The package does not match the approved script identity".into());
        }
    }
    Ok(())
}

pub(super) fn lifecycle(args: &Value) -> Result<(), String> {
    let origin = managed_origin(&args["expected_origin"])?;
    if args["target_token"].as_str().unwrap_or("").is_empty() {
        return Err("A current target token is required".into());
    }
    verify_hashes(args)?;
    if args["op"] == "replace" {
        args_for(args, &["target_token", "expected_origin", "source_sha256", "package"], &["previous_sha256", "script_id"])?;
        package_arguments(args, origin)
    } else {
        args_for(args, &["target_token", "expected_origin", "source_sha256", "script_id"], &[])
    }
}

pub(super) fn catalog(args: &Value) -> Result<(), String> {
    exact_generation(&args["expected_generation"])?;
    let identity = ["script_id", "expected_origin", "source_sha256"];
    match args["op"].as_str() {
        Some("list") => return args_for(args, &[], &[]),
        Some("set_global") => return args_for(args, &["enabled", "expected_enabled"], &[]),
        Some("get" | "remove") => args_for(args, &identity, &[])?,
        Some("read_file" | "write_file") => return catalog_file(args),
        Some("set_enabled") => args_for(args, &["script_id", "expected_origin", "source_sha256", "enabled"], &[])?,
        Some("save") => args_for(args, &["expected_origin", "source_sha256", "package"], &["previous_sha256"])?,
        _ => return Err("Invalid userscript catalog operation".into()),
    }
    let origin = catalog_scope(&args["expected_origin"])?;
    verify_hashes(args)?;
    if args["op"] == "save" { package_arguments(args, origin)?; }
    Ok(())
}

fn catalog_file(args: &Value) -> Result<(), String> {
    let required: &[_] = if args["op"] == "write_file" {
        &["script_id", "expected_origin", "source_sha256", "path", "text"]
    } else {
        &["script_id", "expected_origin", "source_sha256", "path"]
    };
    args_for(args, required, &["expected_origins"])?;
    verify_hashes(args)?;
    let primary = catalog_scope(&args["expected_origin"])?;
    let path = args["path"].as_str().filter(|path| path_name(path));
    if path.is_none() {
        return Err("Use a relative package file path".into());
    }
    if let Some(value) = args.get("expected_origins") {
        if primary == "all-websites" { return Err("Global scope cannot be combined with exact origins".into()); }
        let scopes = value.as_array().ok_or("Expected a list of exact origins")?;
        if scopes.first().and_then(Value::as_str) != Some(primary) {
            return Err("Expected origins must start with the approved primary origin".into());
        }
        let mut seen = HashSet::with_capacity(scopes.len());
        for scope in scopes {
            if !seen.insert(managed_origin(scope)?) {
                return Err("List each website only once".into());
            }
        }
    }
    Ok(())
}

pub(super) fn backup(args: &Value) -> Result<(), String> {
    exact_generation(&args["expected_generation"])?;
    catalog_scope(&args["expected_origin"])?;
    match args["op"].as_str() {
        Some("export") => args_for(args, &["expected_origin"], &[]),
        Some("import") => args_for(args, &["expected_origin", "backup"], &[]),
        _ => Err("Unknown backup operation".into()),
    }
}

pub(super) fn extension_admin(args: &Value) -> Result<(), String> {
    exact_generation(&args["expected_generation"])?;
    let id = ["extension_id"];
    match args["op"].as_str() {
        Some("list") => return args_for(args, &[], &[]),
        Some("request_install" | "uninstall") => args_for(args, &id, &[])?,
        Some("set_enabled") => args_for(args, &["extension_id", "enabled"], &["expected_enabled"])?,
        _ => return Err("Invalid browser extension management operation".into()),
    }
    if !args["extension_id"].as_str().is_some_and(|id| id.len() == 32 && id.bytes().all(|b| (b'a'..=b'p').contains(&b))) {
        return Err("An exact Chrome extension ID is required".into());
    }
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::super::command;
    use serde_json::{Value, json};

    const GEN: &str = "12345678-1234-1234-1234-123456789abc";
    const ORIGIN: &str = "https://example.test";
    const SHA: &str = "af8ad418a5ae57114d6754aa1f3256250f19e6ff7672abfb3f32cb847be1365b";
    const SCRIPT: &str = "codex-ecac8d360595f860e648c6920367dcc0597ace13";
    const EXTENSION: &str = "abcdefghijklmnopabcdefghijklmnop";

    fn envelope(mut args: Value) -> Value {
        args["expected_generation"] = json!(GEN);
        args["request_id"] = json!("new-tool-request-1");
        args
    }

    fn package() -> Value {
        json!({"name":"Page \u{03bc}","namespace":"Bridge","origin":ORIGIN,"runAt":"document_start","allFrames":true,
            "entry":"src/main.ts","files":[{"path":"types.d.ts","source":"declare let kind: string;\n"},
            {"path":"src/main.ts","source":"const text: string = \"\u{03c0}\";\n"},{"path":"data.txt","source":"value"}]})
    }

    #[test]
    fn typed_catalog_round_trip_stays_targetless() {
        for args in [
            json!({"op":"list"}),
            json!({"op":"set_global","enabled":true,"expected_enabled":false}),
            json!({"op":"get","script_id":SCRIPT,"expected_origin":ORIGIN,"source_sha256":SHA}),
            json!({"op":"set_enabled","enabled":false,"script_id":SCRIPT,"expected_origin":ORIGIN,"source_sha256":SHA}),
            json!({"op":"remove","script_id":SCRIPT,"expected_origin":ORIGIN,"source_sha256":SHA}),
            json!({"op":"save","expected_origin":ORIGIN,"source_sha256":SHA,"package":package()}),
        ] {
            let wire = command("userscript_catalog", envelope(args.clone())).unwrap();
            assert_eq!(wire["arguments"], args);
            assert_eq!(wire["expected_generation"], GEN);
            assert_eq!(wire["request_id"], "new-tool-request-1");
        }
    }

    #[test]
    fn isolated_global_package_hash_includes_execution_world() {
        use sha2::{Digest, Sha256};
        let mut p = package();
        p["origin"] = json!("all-websites");
        p["world"] = json!("isolated");
        let canonical = format!(
            "{{\"name\":{},\"namespace\":{},\"origin\":{},\"runAt\":{},\"allFrames\":{},\"entry\":{},\"files\":[{}],\"world\":\"isolated\"}}",
            p["name"], p["namespace"], p["origin"], p["runAt"], p["allFrames"], p["entry"],
            p["files"].as_array().unwrap().iter().map(|f| format!("{{\"path\":{},\"source\":{}}}", f["path"], f["source"])).collect::<Vec<_>>().join(",")
        );
        let args = json!({"op":"save","expected_origin":"all-websites","source_sha256":format!("{:x}",Sha256::digest(canonical.as_bytes())),"package":p});
        assert!(command("userscript_catalog", envelope(args.clone())).is_ok());
        let mut wrong = args;
        wrong["package"]["world"] = json!("page");
        assert!(command("userscript_catalog", envelope(wrong)).is_err());
    }

    #[test]
    fn exact_web_origins_are_not_filtered_by_host_or_port() {
        for origin in ["https://chatgpt.com", "https://accounts.google.com", "https://account.3lc.ai", "http://localhost:8080", "https://example.test:8443"] {
            let args = json!({"op":"get","script_id":SCRIPT,"expected_origin":origin,"source_sha256":SHA});
            let wire = command("userscript_catalog", envelope(args.clone())).unwrap();
            assert_eq!(wire["arguments"], args);
        }
    }

    #[test]
    fn catalog_preconditions_fail_closed() {
        let mut stale = envelope(json!({"op":"list"}));
        stale["expected_generation"] = json!("not-a-generation");
        assert!(command("userscript_catalog", stale).is_err());
        for args in [
            json!({"op":"list","target_token":"unneeded"}),
            json!({"op":"set_global","enabled":true}),
            json!({"op":"get","script_id":SCRIPT,"expected_origin":"chrome://extensions","source_sha256":SHA}),
            json!({"op":"get","script_id":SCRIPT,"expected_origin":"https://example.test/","source_sha256":SHA}),
            json!({"op":"get","script_id":"not-an-id","expected_origin":ORIGIN,"source_sha256":SHA}),
            json!({"op":"get","script_id":SCRIPT,"expected_origin":ORIGIN,"source_sha256":"not-a-sha"}),
        ] {
            assert!(command("userscript_catalog", envelope(args.clone())).is_err(), "{args}");
        }
    }

    #[test]
    fn package_file_round_trips_preserve_text_and_exact_scope() {
        let base = json!({
            "op": "read_file", "script_id": SCRIPT, "expected_origin": ORIGIN,
            "source_sha256": SHA, "path": format!("nested/{}/entry.ts", "a".repeat(140)),
        });
        let wire = command("userscript_catalog", envelope(base.clone())).unwrap();
        assert_eq!(wire["arguments"], base);
        assert!(wire.get("target_token").is_none());

        let mut write = base.clone();
        write["op"] = json!("write_file");
        write["expected_origin"] = json!("http://localhost:9876");
        write["expected_origins"] = json!(["http://localhost:9876", ORIGIN, "https://another.test:8443", "https://chatgpt.com", "https://accounts.google.com", "https://account.3lc.ai", "https://chatgpt.com.:8443"]);
        for source in [String::new(), "a\r\n😀".repeat(55_000)] {
            write["text"] = json!(source);
            let wire = command("userscript_catalog", envelope(write.clone())).unwrap();
            assert_eq!(wire["arguments"], write);
        }

        for (key, invalid) in [
            ("path", json!("../entry.ts")),
            ("path", json!("nested//entry.ts")),
            ("path", json!("/entry.ts")),
            ("path", json!("C:\\entry.ts")),
            ("path", json!("nested/./entry.ts")),
            ("text", json!(null)),
            ("expected_origin", json!("http://localhost:9876/")),
            ("expected_origins", json!([ORIGIN, "http://localhost:9876"])),
            ("expected_origins", json!(["http://localhost:9876", "http://localhost:9876"])),
            ("expected_origins", json!(["http://localhost:9876", "chrome://extensions"])),
            ("expected_origins", json!(["http://localhost:9876", "https://user@example.test"])),
            ("expected_origins", json!(["http://localhost:9876", "https://example.test/wrong"])),
        ] {
            let mut invalid_write = write.clone();
            invalid_write[key] = invalid;
            assert!(command("userscript_catalog", envelope(invalid_write)).is_err(), "{key}");
        }
        write.as_object_mut().unwrap().remove("text");
        assert!(command("userscript_catalog", envelope(write)).is_err());
        let mut read_with_text = base.clone();
        read_with_text["text"] = json!("unneeded");
        assert!(command("userscript_catalog", envelope(read_with_text)).is_err());
        let mut legacy_with_path = base.clone();
        legacy_with_path["op"] = json!("get");
        assert!(command("userscript_catalog", envelope(legacy_with_path)).is_err());
        let mut local_scope = base;
        local_scope.as_object_mut().unwrap().remove("path");
        local_scope["op"] = json!("get");
        local_scope["expected_origin"] = json!("http://localhost:9876");
        assert!(command("userscript_catalog", envelope(local_scope)).is_ok());
    }

    #[test]
    fn authoring_does_not_cap_package_file_count_or_content_size() {
        use sha2::{Digest, Sha256};
        let large_source = "c".repeat(300_000);
        let mut entries = vec![];
        let mut files = vec![];
        for i in 0..35 {
            let path = format!("data/asset{i}.txt");
            let content = if i == 0 { large_source.as_str() } else { "" };
            files.push(json!({"path": path, "source": content}));
            entries.push(format!(r#"{{"path":"{path}","source":"{content}"}}"#));
        }
        files.push(json!({"path": "entry.js", "source": ""}));
        entries.push(r#"{"path":"entry.js","source":""}"#.into());
        let package = json!({
            "name":"Large", "namespace":"Fixture", "origin":ORIGIN, "runAt":"document_end",
            "allFrames":false, "entry":"entry.js", "files":files,
        });
        let canonical = format!(
            r#"{{"name":"Large","namespace":"Fixture","origin":"{ORIGIN}","runAt":"document_end","allFrames":false,"entry":"entry.js","files":[{}]}}"#,
            entries.join(",")
        );
        let sha = format!("{:x}", Sha256::digest(canonical.as_bytes()));
        let save = envelope(json!({"op":"save","expected_origin":ORIGIN,"source_sha256":sha,"package":package}));
        assert!(command("userscript_catalog", save).is_ok());

        let legacy_sha = format!("{:x}", Sha256::digest(large_source.as_bytes()));
        let install = envelope(json!({
            "target_token":"fixture", "expected_origin":ORIGIN,
            "source_sha256":legacy_sha, "script_source":large_source,
        }));
        assert!(command("install_userscript", install).is_ok());
    }

    #[test]
    fn typescript_source_hash_is_canonical_and_reload_targets_only_an_exact_revision() {
        // Identity and SHA were generated from the ordered source object via JS JSON.stringify.
        let replace = json!({"op":"replace","target_token":"exact","script_id":SCRIPT,
            "expected_origin":ORIGIN,"source_sha256":SHA,"package":package()});
        assert!(command("manage_userscript", envelope(replace.clone())).is_ok());
        let mut changed = replace.clone();
        changed["package"]["files"][1]["source"] = json!("const text: number = 1;");
        assert!(command("manage_userscript", envelope(changed)).unwrap_err().contains("SHA-256"));
        let mut traversal = replace.clone();
        traversal["package"]["files"][0]["path"] = json!("../types.d.ts");
        assert!(command("manage_userscript", envelope(traversal)).unwrap_err().contains("relative"));
        let mut declaration = replace.clone();
        declaration["package"]["entry"] = json!("types.d.ts");
        assert!(command("manage_userscript", envelope(declaration)).unwrap_err().contains("final executable"));
        let reload = json!({"op":"reload","target_token":"exact","script_id":SCRIPT,
            "expected_origin":ORIGIN,"source_sha256":SHA});
        let wire = command("manage_userscript", envelope(reload.clone())).unwrap();
        assert_eq!(wire["arguments"], reload);
        let mut no_id = reload.clone();
        no_id.as_object_mut().unwrap().remove("script_id");
        assert!(command("manage_userscript", envelope(no_id)).is_err());
        let mut wrong_package = reload;
        wrong_package["package"] = package();
        assert!(command("manage_userscript", envelope(wrong_package)).is_err());
    }

    #[test]
    fn extension_operations_have_no_untyped_or_implicit_destruction_options() {
        for args in [
            json!({"op":"list"}),json!({"op":"set_enabled","extension_id":EXTENSION,"enabled":false,"expected_enabled":true}),
            json!({"op":"request_install","extension_id":EXTENSION}),json!({"op":"uninstall","extension_id":EXTENSION}),
        ] {
            let wire = command("manage_extensions", envelope(args.clone())).unwrap();
            assert_eq!(wire["arguments"], args);
        }
        for args in [
            json!({"op":"list","extension_id":EXTENSION}),
            json!({"op":"set_enabled","extension_id":EXTENSION}),
            json!({"op":"uninstall","extension_id":EXTENSION,"force":true}),
            json!({"op":"uninstall","extension_id":format!("{EXTENSION}\n")}),
            json!({"op":"request_install","extension_id":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaq"}),
            json!({"op":"request_install","extension_id":EXTENSION,"url":"https://example.test/foo.crx"}),
        ] {
            assert!(command("manage_extensions", envelope(args.clone())).is_err(), "{args}");
        }
    }
}
