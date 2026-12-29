//! Direct Control extension session and durable action receipts.

#[cfg(unix)]
#[path = "browser_diagnostics.rs"]
mod request_diagnostics;

#[cfg(unix)]
#[path = "browser_private.rs"]
mod private_io;

#[cfg(unix)]
#[path = "browser_files.rs"]
mod file_io;

#[cfg(unix)]
mod unix {
    use super::request_diagnostics::{Diagnostics, PROTOCOL};
    use serde_json::{Value, json};
    use sha2::{Digest, Sha256};
    use std::{
        collections::{HashMap, VecDeque},
        fs::{self, File, OpenOptions},
        io::{self, BufRead, BufReader, Write},
        os::unix::fs::{MetadataExt, OpenOptionsExt},
        path::{Component, Path, PathBuf},
        sync::{Arc, Condvar, Mutex},
        time::{Duration, Instant},
    };

    const MAX_NATIVE: usize = 1_000_000;

    const READ_ONLY: &[&str] = &[
        "bridge_status",
        "list_tabs",
        "snapshot",
        "screenshot",
        "download_status",
        "debugger_status",
    ];
    type Result<T> = std::result::Result<T, String>;

    fn error(value: impl std::fmt::Display) -> String {
        value.to_string()
    }
    fn readonly(name: &str, arguments: &Value) -> bool {
        READ_ONLY.contains(&name)
            || (name == "userscript_catalog" && arguments["op"] == "read_file")
            || (name == "window_bounds" && arguments["action"] == "read")
    }
    fn normalize(path: &Path) -> PathBuf {
        let mut result = PathBuf::new();
        for part in path.components() {
            match part {
                Component::CurDir => {}
                Component::ParentDir => {
                    if result.file_name().is_some_and(|name| name != "..") {
                        result.pop();
                    } else if !result.has_root() {
                        result.push("..");
                    }
                }
                other => result.push(other.as_os_str()),
            }
        }
        if result.as_os_str().is_empty() {
            result.push(".");
        }
        result
    }
    fn profile_check(identity: &Value, config: &Value) -> Value {
        let Some(expected) = config
            .get("expected_user_data_dir")
            .and_then(Value::as_str)
            .filter(|v| !v.is_empty())
        else {
            return json!({"state":"not_pinned","expected_user_data_dir":null});
        };
        let state = match identity.get("user_data_dir").and_then(Value::as_str) {
            None => "unverified",
            Some(actual) if normalize(Path::new(actual)) == normalize(Path::new(expected)) => {
                "verified"
            }
            _ => "mismatch",
        };
        json!({"state":state,"expected_user_data_dir":expected})
    }

    // Match Python json.dumps(sort_keys=True)'s durable fingerprint format,
    // including ASCII escaping, spaces and normalized scientific exponents.
    fn canonical(value: &Value, output: &mut String) {
        match value {
            Value::String(text) => {
                output.push('"');
                for ch in text.chars() {
                    match ch {
                        '"' => output.push_str("\\\""),
                        '\\' => output.push_str("\\\\"),
                        '\n' => output.push_str("\\n"),
                        '\r' => output.push_str("\\r"),
                        '\t' => output.push_str("\\t"),
                        '\u{8}' => output.push_str("\\b"),
                        '\u{c}' => output.push_str("\\f"),
                        c if !(' '..='~').contains(&c) => {
                            for part in c.encode_utf16(&mut [0; 2]) {
                                output.push_str(&format!("\\u{part:04x}"));
                            }
                        }
                        c => output.push(c),
                    }
                }
                output.push('"');
            }
            Value::Array(values) => {
                output.push('[');
                for (i, value) in values.iter().enumerate() {
                    if i > 0 {
                        output.push_str(", ");
                    }
                    canonical(value, output);
                }
                output.push(']');
            }
            Value::Object(values) => {
                output.push('{');
                let mut entries: Vec<_> = values.iter().collect();
                entries.sort_by(|a, b| a.0.cmp(b.0));
                for (i, (key, value)) in entries.into_iter().enumerate() {
                    if i > 0 {
                        output.push_str(", ");
                    }
                    canonical(&json!(key), output);
                    output.push_str(": ");
                    canonical(value, output);
                }
                output.push('}');
            }
            Value::Number(number) if number.is_f64() => {
                let repr = format!("{:?}", number.as_f64().unwrap());
                if let Some((mantissa, exponent)) = repr.split_once('e') {
                    let exponent: i32 = exponent.parse().unwrap();
                    output.push_str(&format!(
                        "{mantissa}e{}{exponent:02}",
                        if exponent < 0 { "-" } else { "+" },
                        exponent = exponent.unsigned_abs()
                    ));
                } else {
                    output.push_str(&repr);
                }
            }
            _ => output.push_str(&value.to_string()),
        }
    }
    fn fingerprint(name: &str, arguments: &Value) -> String {
        let mut text = String::new();
        canonical(&json!({"name":name,"arguments":arguments}), &mut text);
        format!("{:x}", Sha256::digest(text.as_bytes()))
    }

    struct Pending {
        id: String,
        token: Option<String>,
        generation: String,
        response: Arc<(Mutex<Option<Value>>, Condvar)>,
        pdf: Arc<Mutex<Option<super::file_io::PdfOutput>>>,
    }
    #[derive(Default)]
    struct Session {
        generation: Option<String>,
        profile_id: Value,
        profile_matches: bool,
        pending: Option<Pending>,
        diagnostic_protocol: bool,
        diagnostics: Diagnostics,
    }
    type Shared = Arc<(Mutex<Session>, Condvar)>;
    fn receive(shared: &Shared, config: &Value, message: Value) -> Result<()> {
        if !message.is_object() {
            return Err("Native message must be an object".into());
        }
        let mut session = shared.0.lock().map_err(error)?;
        if message.get("hello").and_then(Value::as_bool) == Some(true) {
            if message.get("extension_id") != config.get("extension_id") {
                return Err("Extension identity mismatch".into());
            }
            session.generation = Some(
                message
                    .get("generation")
                    .and_then(Value::as_str)
                    .ok_or("Native generation required")?
                    .to_owned(),
            );
            session.diagnostic_protocol =
                message.get("diagnostic_protocol").and_then(Value::as_str) == Some(PROTOCOL);
            session.profile_id = message.get("profile_id").cloned().unwrap_or(Value::Null);
            session.profile_matches = config
                .get("expected_profile_id")
                .filter(|v| !v.is_null() && *v != "")
                .is_none_or(|expected| *expected == session.profile_id);
            shared.1.notify_all();
        } else if message.get("diagnostic_phase").is_some() {
            // A progress observation is never an action completion.
            session.diagnostics.phase(&message);
        } else if message.get("pdf_chunk").is_some() {
            // Stream data never enters the response cache or diagnostics payload.
            if let Some(pending) = &session.pending {
                if message["request_id"] == pending.id
                    && message["generation"] == pending.generation
                    && session.generation.as_deref() == Some(pending.generation.as_str())
                    && pending
                        .token
                        .as_deref()
                        .is_some_and(|token| message["diagnostic_token"] == token)
                {
                    if let Some(output) = pending.pdf.lock().map_err(error)?.as_mut() {
                        output.chunk(&message["pdf_chunk"]);
                    }
                }
            }
        } else {
            session.diagnostics.reply(&message);
            if let Some(pending) = &session.pending {
                let matches = message.get("request_id").and_then(Value::as_str)
                    == Some(pending.id.as_str())
                    && pending.token.as_ref().is_none_or(|token| {
                        message.get("diagnostic_token").and_then(Value::as_str)
                            == Some(token.as_str())
                            && message.get("generation").and_then(Value::as_str)
                                == Some(pending.generation.as_str())
                    });
                if matches {
                    let mut response = pending.response.0.lock().map_err(error)?;
                    if response.is_none() {
                        *response = Some(message);
                        pending.response.1.notify_all();
                    }
                }
            }
        }
        Ok(())
    }
    struct Cache {
        entries: HashMap<String, Value>,
        order: VecDeque<String>,
    }
    impl Cache {
        fn new() -> Self {
            Self {
                entries: HashMap::new(),
                order: VecDeque::new(),
            }
        }
        fn insert(&mut self, id: String, value: Value) {
            if !self.entries.contains_key(&id) {
                self.order.push_back(id.clone());
            }
            self.entries.insert(id, value);
            while self.order.len() > 32 {
                if let Some(old) = self.order.pop_front() {
                    self.entries.remove(&old);
                }
            }
        }
    }
    struct StatusStore {
        seen: HashMap<String, Value>,
        cache: Cache,
        reads: Cache,
        active: Option<Value>,
    }
    impl StatusStore {
        fn response(&self, id: &str) -> Value {
            let cached = self.cache.entries.get(id).or_else(|| {
                self.reads
                    .entries
                    .get(id)
                    .and_then(|entry| entry.get("response"))
            });
            if let Some(response) = cached.filter(|response| response["state"] == "completed") {
                let mut response = response.clone();
                response["cached"] = json!(true);
                return response;
            }
            if self
                .active
                .as_ref()
                .is_some_and(|active| active["request_id"] == id)
            {
                let state = if self
                    .seen
                    .get(id)
                    .is_some_and(|entry| entry["state"] == "dispatched")
                {
                    "dispatched"
                } else {
                    "in_progress"
                };
                return json!({"state":state,"reconcile_read_only":true});
            }
            let state = self
                .seen
                .get(id)
                .and_then(|entry| entry.get("state"))
                .or_else(|| cached.and_then(|response| response.get("state")))
                .cloned()
                .unwrap_or(json!("unknown"));
            let mut response = json!({"state":state});
            if let Some(effect) = self.seen.get(id).and_then(|entry| entry.get("file_effect")) {
                response["file_effect"] = effect.clone();
            }
            if state == "unknown" {
                response["observation"] = json!(
                    "Request not observed; it may still be queued. Do not infer that it was never dispatched or retry a mutation."
                );
            }
            response
        }
    }
    type Status = Arc<Mutex<StatusStore>>;

    fn status_response(status: &Status, shared: &Shared, id: &str) -> Result<Value> {
        let mut response = status.lock().map_err(error)?.response(id);
        let mut session = shared.0.lock().map_err(error)?;
        if response.get("generation").is_none() {
            response["generation"] = json!(session.generation);
        }
        if let Some(diagnostics) = session.diagnostics.view(id) {
            response["diagnostics"] = diagnostics;
        }
        Ok(response)
    }

    struct Host {
        config: Value,
        identity: Value,
        profile: Value,
        shared: Shared,
        journal: PathBuf,
        status: Status,
        response_timeout: Duration,
    }
    impl Host {
        fn new(root: &Path, config: Value, identity: Value) -> Result<Self> {
            let journal = root.join("requests.jsonl");
            let mut seen = HashMap::new();
            match File::open(&journal) {
                Ok(file) => {
                    for line in BufReader::new(file).lines() {
                        let value: Value =
                            serde_json::from_str(&line.map_err(error)?).map_err(error)?;
                        let id = value
                            .get("request_id")
                            .and_then(Value::as_str)
                            .ok_or("Invalid native request journal")?
                            .to_owned();
                        seen.insert(id, value);
                    }
                }
                Err(e) if e.kind() == io::ErrorKind::NotFound => {}
                Err(e) => return Err(error(e)),
            }
            let profile = profile_check(&identity, &config);
            Ok(Self {
                config,
                identity,
                profile,
                shared: Arc::new((
                    Mutex::new(Session {
                        profile_matches: true,
                        ..Default::default()
                    }),
                    Condvar::new(),
                )),
                journal,
                status: Arc::new(Mutex::new(StatusStore {
                    seen,
                    cache: Cache::new(),
                    reads: Cache::new(),
                    active: None,
                })),
                response_timeout: Duration::from_secs(20),
            })
        }
        fn record(&mut self, value: Value) -> Result<()> {
            let mut file = OpenOptions::new()
                .create(true)
                .append(true)
                .mode(0o600)
                .open(&self.journal)
                .map_err(error)?;
            serde_json::to_writer(&mut file, &value).map_err(error)?;
            file.write_all(b"\n").map_err(error)?;
            file.flush().map_err(error)?;
            file.sync_all().map_err(error)?;
            // A first journal entry is not crash durable until its directory
            // entry is durable too. Do this before admitting the action.
            File::open(
                self.journal
                    .parent()
                    .ok_or("Native journal directory unavailable")?,
            )
            .map_err(error)?
            .sync_all()
            .map_err(error)?;
            self.status.lock().map_err(error)?.seen.insert(
                value["request_id"]
                    .as_str()
                    .ok_or("Invalid journal request ID")?
                    .to_owned(),
                value,
            );
            Ok(())
        }
        fn generation(&self) -> Value {
            self.shared
                .0
                .lock()
                .unwrap()
                .generation
                .as_ref()
                .map_or(Value::Null, |v| json!(v))
        }
        fn handle(
            &mut self,
            request: Value,
            mut send: impl FnMut(&Value) -> Result<()>,
        ) -> Result<Value> {
            let id = request
                .get("request_id")
                .and_then(Value::as_str)
                .filter(|id| {
                    !id.is_empty()
                        && id.chars().count() <= 120
                        && id.chars().all(|c| c.is_alphanumeric() || "._-".contains(c))
                })
                .ok_or("Stable request_id required")?
                .to_owned();
            if request.get("operation").and_then(Value::as_str) == Some("status") {
                return status_response(&self.status, &self.shared, &id);
            }
            let name = request
                .get("name")
                .and_then(Value::as_str)
                .ok_or("Native tool name required")?;
            let args = request.get("arguments").cloned().unwrap_or(json!({}));
            if !args.is_object() {
                return Err("Native arguments must be an object".into());
            }
            let fingerprint = fingerprint(name, &args);
            let known_generation = self.generation();
            {
                let status = self.status.lock().map_err(error)?;
                if let Some(saved) = status.seen.get(&id) {
                    if saved.get("fingerprint").and_then(Value::as_str) != Some(&fingerprint) {
                        return Err("Request ID belongs to different arguments".into());
                    }
                    if let Some(response) = status.cache.entries.get(&id) {
                        let mut response = response.clone();
                        response["cached"] = json!(true);
                        return Ok(response);
                    }
                    return Ok(
                        json!({"state":saved["state"],"reconcile_read_only":true,"generation":known_generation}),
                    );
                }
                if let Some(saved) = status.reads.entries.get(&id) {
                    if saved.get("fingerprint").and_then(Value::as_str) != Some(&fingerprint) {
                        return Err("Request ID belongs to different arguments".into());
                    }
                    let mut response = saved["response"].clone();
                    response["cached"] = json!(true);
                    return Ok(response);
                }
            }
            let (generation, profile_matches) = {
                let session = self.shared.0.lock().map_err(error)?;
                (session.generation.clone(), session.profile_matches)
            };
            // OS process metadata is diagnostic only. Control follows the
            // connected extension's saved profile identity, even when Chromium
            // hides its environment or reports a different startup directory.
            if name != "bridge_status" && !profile_matches {
                return Ok(
                    json!({"state":"profile_mismatch","dispatched":false,"profile":self.identity,"profile_check":self.profile,"profile_id_matches":profile_matches}),
                );
            }
            if !["list_tabs", "bridge_status"].contains(&name)
                && request
                    .get("expected_generation")
                    .cloned()
                    .unwrap_or(Value::Null)
                    != generation.as_ref().map_or(Value::Null, |v| json!(v))
            {
                return Ok(
                    json!({"state":"generation_mismatch","dispatched":false,"generation":generation}),
                );
            }
            if generation.is_none() {
                return Err("Extension not connected".into());
            }
            let file_destination = if name == "print_pdf" || name == "save_download" {
                if !self.shared.0.lock().map_err(error)?.diagnostic_protocol {
                    return Err("File export requires the updated extension".into());
                }
                Some(super::file_io::output_destination(
                    &args,
                    &self.config,
                    name == "print_pdf",
                )?)
            } else {
                None
            };
            let pdf = Arc::new(Mutex::new(None));
            let pending = Arc::new((Mutex::new(None), Condvar::new()));
            let (diagnostic_token, correlated) = {
                let mut session = self.shared.0.lock().map_err(error)?;
                let correlated = session.diagnostic_protocol;
                let token = session.diagnostics.begin(
                    &id,
                    name,
                    generation.as_deref().unwrap(),
                    correlated,
                )?;
                session.pending = Some(Pending {
                    id: id.clone(),
                    token: correlated.then(|| token.clone()),
                    generation: generation.clone().unwrap(),
                    response: pending.clone(),
                    pdf: pdf.clone(),
                });
                (token, correlated)
            };
            self.status.lock().map_err(error)?.active = Some(json!({"request_id":id,"name":name}));
            let is_read = readonly(name, &args);
            let outcome = (|| {
                let private_root = self.journal.parent().ok_or("Native root unavailable")?;
                let outbound_args = if name == "upload_files" {
                    let upload = if args.get("source_pc").is_some() {
                        super::file_io::explicit_upload(&args, &self.config)?
                    } else {
                        args.clone()
                    };
                    super::private_io::upload_args(&upload)?
                } else {
                    super::private_io::prepare(name, &args, private_root)?
                };
                self.shared
                    .0
                    .lock()
                    .map_err(error)?
                    .diagnostics
                    .native(&diagnostic_token, "payload_prepared");
                if !is_read {
                    let mut entry = json!({"request_id":id,"fingerprint":fingerprint,"state":"dispatched","name":name});
                    if let Some(path) = &file_destination {
                        entry["file_effect"] = json!({"output_pc":args["output_pc"],"output_path":args["output_path"],"native_path":path.path,"overwrite":false});
                    }
                    self.record(entry)?;
                    self.shared
                        .0
                        .lock()
                        .map_err(error)?
                        .diagnostics
                        .native(&diagnostic_token, "journal_recorded");
                }
                let mut outbound = json!({"request_id":id,"name":name,"arguments":outbound_args});
                if let Some(path) = &file_destination
                    && name == "print_pdf"
                {
                    *pdf.lock().map_err(error)? = Some(super::file_io::PdfOutput::create(path)?);
                    outbound["pdf_stream_protocol"] = json!("pdf_chunks_v1");
                }
                if name == "download_status" || name == "save_download" {
                    outbound["expected_generation"] = json!(generation);
                }
                if name == "save_download" {
                    outbound["private_export_protocol"] = json!("download_save_v1");
                }
                if super::private_io::is_private(name) {
                    outbound["private_export_protocol"] = json!("private_field_v1");
                }
                if correlated {
                    outbound["diagnostic_protocol"] = json!(PROTOCOL);
                    outbound["diagnostic_token"] = json!(diagnostic_token);
                }
                self.shared
                    .0
                    .lock()
                    .map_err(error)?
                    .diagnostics
                    .native(&diagnostic_token, "send_started");
                let sent = send(&outbound);
                self.shared.0.lock().map_err(error)?.diagnostics.native(
                    &diagnostic_token,
                    if sent.is_ok() {
                        "send_finished"
                    } else {
                        "send_failed"
                    },
                );
                let message = if sent.is_ok() {
                    self.shared
                        .0
                        .lock()
                        .map_err(error)?
                        .diagnostics
                        .wait_started(&diagnostic_token, self.response_timeout);
                    let response = pending.0.lock().map_err(error)?;
                    let (response, _) = pending
                        .1
                        .wait_timeout_while(response, self.response_timeout, |v| v.is_none())
                        .map_err(error)?;
                    response.clone()
                } else {
                    None
                };
                self.shared
                    .0
                    .lock()
                    .map_err(error)?
                    .diagnostics
                    .wait_closed(&diagnostic_token);
                self.shared.0.lock().map_err(error)?.diagnostics.native(
                    &diagnostic_token,
                    if message.is_some() {
                        "response_received"
                    } else if sent.is_ok() {
                        "response_wait_expired"
                    } else {
                        "response_unavailable"
                    },
                );
                let mut response = if let Some(message) = message.filter(|_| {
                    self.generation() == generation.as_ref().map_or(Value::Null, |v| json!(v))
                }) {
                    let mut response = json!({"state":"completed","generation":self.generation()});
                    if let Some(value) = message.get("error") {
                        response["error"] = if super::private_io::is_private(name) {
                            json!(
                                "Private field transfer failed; reconcile request status before retrying"
                            )
                        } else {
                            value.clone()
                        };
                    } else {
                        if super::private_io::is_private(name) {
                            match super::private_io::finish(
                                name,
                                &args,
                                message.get("result").unwrap_or(&Value::Null),
                                self.journal.parent().unwrap(),
                            ) {
                                Ok(safe) => response["result"] = safe,
                                Err(_) => {
                                    response["error"] = json!(
                                        "Private field storage failed; reconcile the local handle before retrying"
                                    )
                                }
                            }
                        } else if name == "print_pdf" {
                            let mut output = pdf.lock().map_err(error)?;
                            match output
                                .as_mut()
                                .ok_or("PDF output unavailable")?
                                .finish(message.get("result").unwrap_or(&Value::Null), &args)
                            {
                                Ok(result) => response["result"] = result,
                                Err(failure) => {
                                    response["error"] = json!(format!(
                                        "{failure}; reconcile the original request and explicit output path; do not replay"
                                    ))
                                }
                            }
                        } else if name == "save_download" {
                            match super::file_io::save_download(
                                file_destination
                                    .as_ref()
                                    .ok_or("Download output unavailable")?,
                                message.get("result").unwrap_or(&Value::Null),
                                &args,
                            ) {
                                Ok(safe) => response["result"] = safe,
                                Err(failure) => {
                                    response["error"] = json!(format!(
                                        "{failure}; reconcile the original request and output path; do not replay"
                                    ))
                                }
                            }
                        } else if name == "upload_files" {
                            // The page cannot add arbitrary data to upload receipts.
                            response["result"] = json!({"attached":message.pointer("/result/attached")==Some(&Value::Bool(true)),"file_count":args["local_files"].as_array().or_else(||args["paths"].as_array()).map_or(0, Vec::len),"submission_confirmed":false,"source_pc":args.get("source_pc")});
                        } else {
                            response["result"] =
                                message.get("result").cloned().unwrap_or(Value::Null);
                        }
                        if name == "bridge_status" && response["result"].is_object() {
                            let durable_count = self
                                .status
                                .lock()
                                .map_err(error)?
                                .seen
                                .values()
                                .filter(|v| !READ_ONLY.contains(&v["name"].as_str().unwrap_or("")))
                                .count();
                            let session = self.shared.0.lock().map_err(error)?;
                            let result = response["result"].as_object_mut().unwrap();
                            result.insert("native_profile".into(), self.identity.clone());
                            result.insert("profile_check".into(), self.profile.clone());
                            result.insert("profile_id".into(), session.profile_id.clone());
                            result.insert(
                                "profile_id_pinned".into(),
                                json!(
                                    self.config
                                        .get("expected_profile_id")
                                        .is_some_and(|v| !v.is_null() && v != "")
                                ),
                            );
                            result.insert(
                                "profile_id_matches".into(),
                                json!(session.profile_matches),
                            );
                            result.insert("durable_mutation_requests".into(), json!(durable_count));
                        }
                    }
                    response
                } else {
                    json!({"state":"outcome_unknown","generation":self.generation(),"reconcile_read_only":true})
                };
                if is_read {
                    let mut status = self.status.lock().map_err(error)?;
                    status.reads.insert(
                        id.clone(),
                        json!({"fingerprint":fingerprint,"response":response}),
                    );
                    status.active = None;
                } else {
                    let mut terminal = json!({"request_id":id,"fingerprint":fingerprint,"state":response["state"],"name":name});
                    if let Some(path) = &file_destination {
                        terminal["file_effect"] = json!({"output_pc":args["output_pc"],"output_path":args["output_path"],"native_path":path.path,"saved":response.pointer("/result/saved")==Some(&Value::Bool(true)),"bytes":response.pointer("/result/bytes"),"sha256":response.pointer("/result/sha256"),"overwrite":false});
                    }
                    if self.record(terminal).is_err() {
                        // A dispatched action remains uncertain if its terminal
                        // durability fails. Its earlier dispatched entry blocks replay.
                        response = json!({"state":"outcome_unknown","generation":self.generation(),"reconcile_read_only":true});
                    }
                    let mut status = self.status.lock().map_err(error)?;
                    status.cache.insert(id.clone(), response.clone());
                    status.active = None;
                }
                Ok(response)
            })();
            {
                let terminal = match &outcome {
                    Ok(value) if value["state"] == "completed" => "completed",
                    Ok(_) => "outcome_unknown",
                    Err(_) => "native_error",
                };
                let mut session = self.shared.0.lock().map_err(error)?;
                session.diagnostics.finish(&diagnostic_token, terminal);
                session.pending = None;
            }
            self.status.lock().map_err(error)?.active = None;
            outcome
        }
    }

    use axum::{
        Router,
        extract::{
            State,
            ws::{Message, WebSocket, WebSocketUpgrade},
        },
        http::{HeaderMap, StatusCode},
        response::{IntoResponse, Response},
        routing::get,
    };
    use base64::{Engine, engine::general_purpose::STANDARD};
    use ring::hmac;
    use tokio::sync::mpsc;
    type Sender = mpsc::Sender<String>;
    static ACTIVE: Mutex<Option<(Arc<Mutex<Host>>, Sender)>> = Mutex::new(None);
    #[derive(Clone)]
    struct Endpoint {
        host: Arc<Mutex<Host>>,
        key: Arc<hmac::Key>,
        origin: String,
        gate: Arc<tokio::sync::Mutex<()>>,
    }

    pub async fn start(settings: &crate::browser::BrowserConfig) -> anyhow::Result<()> {
        use std::os::unix::fs::DirBuilderExt;
        let root = crate::storage_paths::config_root(
            &crate::util::home_dir().ok_or_else(|| anyhow::anyhow!("HOME required"))?,
        )
        .join("extension");
        fs::DirBuilder::new()
            .recursive(true)
            .mode(0o700)
            .create(&root)?;
        let token = match &settings.token {
            Some(t) => t.clone(),
            None => {
                let path = root.join("pairing-key");
                if !path.exists() {
                    let mut bytes = [0; 32];
                    getrandom::getrandom(&mut bytes)
                        .map_err(|_| anyhow::anyhow!("Pairing key generation failed"))?;
                    let mut file = OpenOptions::new()
                        .create_new(true)
                        .write(true)
                        .mode(0o600)
                        .open(&path)?;
                    writeln!(file, "{}", STANDARD.encode(bytes))?;
                }
                let meta = fs::symlink_metadata(&path)?;
                anyhow::ensure!(
                    meta.is_file()
                        && meta.mode() & 0o077 == 0
                        && meta.uid() == unsafe { libc::geteuid() },
                    "Insecure pairing file"
                );
                let t = fs::read_to_string(path)?.trim().to_string();
                anyhow::ensure!(t.len() >= 32, "Invalid pairing key");
                t
            }
        };
        let manifest: Value = serde_json::from_str(include_str!("../../extension/manifest.json"))?;
        let hash = Sha256::digest(STANDARD.decode(manifest["key"].as_str().unwrap())?);
        let id: String = hash[..16]
            .iter()
            .flat_map(|b| [(b'a' + (b >> 4)) as char, (b'a' + (b & 15)) as char])
            .collect();
        let config = json!({"extension_id":id});
        let host = Host::new(
            &root,
            config,
            json!({"transport":"loopback","profile_directory_verified":false}),
        )
        .map_err(anyhow::Error::msg)?;
        let endpoint = Endpoint {
            host: Arc::new(Mutex::new(host)),
            key: Arc::new(hmac::Key::new(hmac::HMAC_SHA256, token.as_bytes())),
            origin: format!("chrome-extension://{id}"),
            gate: Default::default(),
        };
        let listener = tokio::net::TcpListener::bind(("127.0.0.1", settings.port)).await?;
        let router = Router::new()
            .route("/control", get(upgrade))
            .with_state(endpoint);
        tokio::spawn(async move {
            if let Err(e) = axum::serve(listener, router).await {
                tracing::error!("Extension listener stopped: {e}")
            }
        });
        Ok(())
    }
    async fn upgrade(
        State(ep): State<Endpoint>,
        headers: HeaderMap,
        ws: WebSocketUpgrade,
    ) -> Response {
        if headers.get("origin").and_then(|v| v.to_str().ok()) != Some(&ep.origin) {
            return StatusCode::FORBIDDEN.into_response();
        }
        ws.max_message_size(MAX_NATIVE)
            .on_upgrade(move |ws| async move {
                let _ = session(ep, ws).await;
            })
    }
    async fn read(ws: &mut WebSocket) -> Option<Value> {
        loop {
            match ws.recv().await?.ok()? {
                Message::Text(t) => return serde_json::from_str(&t).ok(),
                Message::Pong(_) | Message::Ping(_) => continue,
                _ => return None,
            }
        }
    }
    async fn session(ep: Endpoint, mut ws: WebSocket) -> Option<()> {
        let mut nonce = [0; 32];
        getrandom::getrandom(&mut nonce).ok()?;
        let challenge = STANDARD.encode(nonce);
        ws.send(Message::Text(
            json!({"challenge":challenge}).to_string().into(),
        ))
        .await
        .ok()?;
        let hello = tokio::time::timeout(Duration::from_secs(5), read(&mut ws))
            .await
            .ok()??;
        let client = hello["nonce"].as_str()?;
        let proof = STANDARD.decode(hello["proof"].as_str()?).ok()?;
        hmac::verify(
            &ep.key,
            format!("extension:{challenge}:{client}").as_bytes(),
            &proof,
        )
        .ok()?;
        let _guard = ep.gate.try_lock().ok()?;
        let proof = STANDARD.encode(hmac::sign(
            &ep.key,
            format!("cli:{challenge}:{client}").as_bytes(),
        ));
        ws.send(Message::Text(json!({"proof":proof}).to_string().into()))
            .await
            .ok()?;
        let hello = tokio::time::timeout(Duration::from_secs(5), read(&mut ws))
            .await
            .ok()??;
        if hello["hello"] != true {
            return None;
        }
        let (tx, mut rx) = mpsc::channel::<String>(8);
        let (shared, config) = {
            let host = ep.host.try_lock().ok()?;
            (host.shared.clone(), host.config.clone())
        };
        receive(&shared, &config, hello).ok()?;
        // A separate retained, one-command-at-a-time path for manager-owned
        // Centeral sync. It cannot dispatch arbitrary browser/MCP operations.
        let (sync_tx, mut sync_rx) = mpsc::channel::<Value>(1);
        let reply_tx = tx.clone();
        let sync_owner=shared.clone();
        let cancellation=std::sync::Arc::new(crate::browser_portable_sync::Cancellation::default());
        let worker_cancellation=cancellation.clone();
        *ACTIVE.lock().ok()? = Some((ep.host.clone(), tx));
        let sync_task = tokio::task::spawn_blocking(move || {
            let mut sync = crate::browser_portable_sync::Session::new(worker_cancellation.clone());
            while let Some(request) = sync_rx.blocking_recv() {
                if worker_cancellation.is_retired() {break;}
                let id = request["id"].clone();
                let admitted=sync_owner.0.lock().map(|owner|owner.profile_matches&&owner.profile_id==request["profile_id"]&&owner.generation.as_deref()==request["generation"].as_str()).unwrap_or(false);
                if !admitted {break;}
                let result = sync.command(request["command"].clone());
                let admitted=sync_owner.0.lock().map(|owner|owner.profile_matches&&owner.profile_id==request["profile_id"]&&owner.generation.as_deref()==request["generation"].as_str()).unwrap_or(false);
                if !admitted {break;}
                let reply = match result {
                    Ok(value) => json!({"portable_sync_reply":id,"value":value}),
                    Err(error) => json!({"portable_sync_reply":id,"error":error}),
                };
                let mut text=reply.to_string();
                if text.len()>MAX_NATIVE {text=json!({"portable_sync_reply":id,"error":"Portable metadata exceeds native frame limit"}).to_string();}
                if reply_tx.blocking_send(text).is_err() { break; }
            }
        });
        let mut ping = tokio::time::interval(Duration::from_secs(15));
        let mut last = Instant::now();
        loop {
            tokio::select! {
                frame=ws.recv()=>match frame{
                    Some(Ok(Message::Text(text)))=>{
                        let Ok(v)=serde_json::from_str::<Value>(&text) else{break};
                        if v["heartbeat"]==true {continue}
                        if let Some(request) = v.get("portable_sync_request") {
                            let admitted = {
                                let Ok(owner) = shared.0.lock() else {break;};
                                v.as_object().is_some_and(|o|o.len()==1) &&
                                    request.as_object().is_some_and(|o|o.len()==4 &&
                                        ["id","generation","profile_id","command"].iter().all(|k|o.contains_key(*k))) &&
                                    control_core::checked_id(&request["id"]).is_ok() &&
                                    owner.profile_matches && owner.profile_id.is_string() &&
                                    owner.profile_id == request["profile_id"] &&
                                    owner.generation.as_deref() == request["generation"].as_str()
                            };
                            if !admitted || sync_tx.try_send(request.clone()).is_err() { break; }
                            continue;
                        }
                        if v.get("hello").is_some()||receive(&shared,&config,v).is_err(){break}
                    },
                    Some(Ok(Message::Pong(_)))=>last=Instant::now(),
                    _=>break
                },
                Some(text)=rx.recv()=>if ws.send(Message::Text(text.into())).await.is_err(){break},
                _=ping.tick()=>if last.elapsed()>Duration::from_secs(45)||ws.send(Message::Ping(Default::default())).await.is_err(){break}
            }
        }
        cancellation.retire();
        drop(sync_tx);
        drop(rx);
        let _ = sync_task.await;
        *ACTIVE.lock().ok()? = None;
        shared.0.lock().ok()?.generation = None;
        Some(())
    }
    pub fn dispatch(request: Value) -> Result<Value> {
        let (host, tx) = ACTIVE
            .lock()
            .map_err(error)?
            .clone()
            .ok_or("Control extension disconnected")?;
        let mut host = host.lock().map_err(error)?;
        host.handle(request, |v| {
            let text = v.to_string();
            if text.len() > MAX_NATIVE {
                return Err("Request too large".into());
            }
            tx.try_send(text).map_err(error)
        })
    }
    #[cfg(test)]
    mod tests {
        use super::*;

        #[tokio::test]
        async fn extension_round_trip() {
            let root = temp();
            let host = Host::new(root.path(), config(), json!({})).unwrap();
            let ep = Endpoint {
                host: Arc::new(Mutex::new(host)),
                key: Arc::new(hmac::Key::new(
                    hmac::HMAC_SHA256,
                    "fixture".repeat(5).as_bytes(),
                )),
                origin: "chrome-extension://test".into(),
                gate: Default::default(),
            };
            let listener = tokio::net::TcpListener::bind(("127.0.0.1", 0))
                .await
                .unwrap();
            let port = listener.local_addr().unwrap().port();
            let router = Router::new().route("/control", get(upgrade)).with_state(ep);
            let server = tokio::spawn(async move { axum::serve(listener, router).await.unwrap() });
            let mut client = tokio::process::Command::new("bun")
                .arg(concat!(
                    env!("CARGO_MANIFEST_DIR"),
                    "/../extension/build-tools/test-connection.mjs"
                ))
                .arg(port.to_string())
                .kill_on_drop(true)
                .spawn()
                .unwrap();
            tokio::time::timeout(Duration::from_secs(10), async {
                while ACTIVE.lock().unwrap().is_none() {
                    assert!(client.try_wait().unwrap().is_none());
                    tokio::time::sleep(Duration::from_millis(10)).await;
                }
                let result = tokio::task::spawn_blocking(|| {
                    crate::browser_mcp::execute_js("control.tabs()", None, || false)
                })
                .await
                .unwrap()
                .unwrap();
                assert_eq!(result["result"]["result"], "list_tabs");
                assert!(client.wait().await.unwrap().success());
            })
            .await
            .unwrap();
            server.abort();
        }
        fn temp() -> tempfile::TempDir {
            let root = std::env::var_os("BROWSER_TEST_TMPDIR")
                .map(PathBuf::from)
                .unwrap_or_else(|| Path::new(env!("CARGO_MANIFEST_DIR")).join(".tmp"));
            fs::create_dir_all(&root).unwrap();
            tempfile::Builder::new()
                .prefix("rust-native-")
                .tempdir_in(root)
                .unwrap()
        }
        fn config() -> Value {
            json!({"extension_id":"test"})
        }
        fn hello(shared: &Shared, config: &Value, generation: &str, profile: &str) {
            receive(shared,config,json!({"hello":true,"extension_id":"test","generation":generation,"build":"fixture","profile_id":profile})).unwrap();
        }
        fn host(root: &Path, config: Value) -> Host {
            let host = Host::new(
                root,
                config.clone(),
                json!({"transport":"loopback","profile_directory_verified":false}),
            )
            .unwrap();
            hello(&host.shared, &config, "generation1", "original-profile");
            host
        }
        fn request(id: &str, name: &str) -> Value {
            json!({"request_id":id,"name":name,"arguments":{},"expected_generation":"generation1"})
        }

        #[test]
        fn unchanged_broker_forwards_managed_actions_and_structured_diagnostics() {
            let root = temp();
            let mut host = host(root.path(), config());
            let shared = host.shared.clone();
            let native_config = host.config.clone();
            let mut info = request("catalog-diagnostic", "userscript_catalog");
            info["arguments"] = json!({"op":"save","expected_origin":"https://example.test","package":{"files":[{"source":"unique-fixture-source"}]}});
            let diagnostic = json!({"message":"TypeScript validation failed","diagnostics":[{"path":"src/main.ts","line":3,"column":7,"length":4,"code":2322,"message":"Type mismatch"}]});
            let result = host
                .handle(info.clone(), |wire| {
                    assert_eq!(wire["name"], "userscript_catalog");
                    assert_eq!(wire["arguments"], info["arguments"]);
                    receive(
                        &shared,
                        &native_config,
                        json!({"request_id":wire["request_id"],"error":diagnostic}),
                    )
                })
                .unwrap();
            assert_eq!(result["state"], "completed");
            assert_eq!(result["error"], diagnostic);
            assert_eq!(
                host.handle(info, |_| panic!("must not redispatch"))
                    .unwrap()["error"],
                diagnostic
            );
            let mut stale = request("stale-management", "manage_extensions");
            stale["expected_generation"] = json!("stale");
            assert_eq!(
                host.handle(stale, |_| panic!("stale action dispatched"))
                    .unwrap()["state"],
                "generation_mismatch"
            );
            let mut manage = request("extension-authorization", "manage_extensions");
            manage["arguments"] = json!({"op":"list"});
            let response=host.handle(manage, |wire| {
                assert_eq!(wire["name"], "manage_extensions");
                assert_eq!(wire["arguments"]["op"], "list");
                receive(&shared, &native_config, json!({"request_id":wire["request_id"],"result":{"status":"approval_required","permission":"management"}}))
            }).unwrap();
            assert_eq!(response["result"]["status"], "approval_required");
            let journal = fs::read_to_string(&host.journal).unwrap();
            assert!(!journal.contains("unique-fixture-source"));
            assert!(!journal.contains("src/main.ts"));
        }

        #[test]
        fn pdf_stream_is_correlated_saved_and_never_replayed() {
            use base64::Engine;
            let root = temp();
            let mut host = host(root.path(), config());
            host.shared.0.lock().unwrap().diagnostic_protocol = true;
            let path = root.path().join("export.pdf");
            let mut req = request("pdf-stream", "print_pdf");
            req["arguments"] =
                json!({"target_token":"target","output_pc":"main","output_path":path});
            let shared = host.shared.clone();
            let conf = host.config.clone();
            let bytes = b"%PDF-fixture";
            let result=host.handle(req.clone(),|wire| {
                let envelope=json!({"request_id":wire["request_id"],"generation":"generation1","diagnostic_token":wire["diagnostic_token"]});
                let mut wrong=envelope.clone();wrong["generation"]=json!("stale");wrong["pdf_chunk"]=json!({"sequence":0,"data":"BAD"});receive(&shared,&conf,wrong)?;
                let mut chunk=envelope.clone();chunk["pdf_chunk"]=json!({"sequence":0,"data":base64::engine::general_purpose::STANDARD.encode(bytes)});receive(&shared,&conf,chunk)?;
                let mut done=envelope;done["result"]=json!({"pdf_stream_complete":true,"bytes":bytes.len(),"chunks":1});receive(&shared,&conf,done)
            }).unwrap();
            assert_eq!(result["result"]["saved"], true);
            assert_eq!(fs::read(&path).unwrap(), bytes);
            assert_eq!(
                host.handle(req, |_| panic!("must not replay")).unwrap()["cached"],
                true
            );
            let journal = fs::read_to_string(&host.journal).unwrap();
            assert!(journal.contains("file_effect"));
            assert!(!journal.contains("JVBER"));
        }
        #[test]
        fn pdf_unknown_retains_partial_file_and_durable_receipt() {
            let root = temp();
            let mut host = host(root.path(), config());
            host.shared.0.lock().unwrap().diagnostic_protocol = true;
            host.response_timeout = Duration::from_millis(1);
            let path = root.path().join("partial.pdf");
            let mut req = request("pdf-unknown", "print_pdf");
            req["arguments"] = json!({"output_pc":"main","output_path":path});
            let result = host.handle(req.clone(), |_| Ok(())).unwrap();
            assert_eq!(result["state"], "outcome_unknown");
            assert!(path.exists());
            let mut restarted = super::tests::host(root.path(), config());
            assert!(
                restarted
                    .handle(req, |_| panic!("must not replay after restart"))
                    .unwrap()["reconcile_read_only"]
                    .as_bool()
                    .unwrap()
            );
        }
        #[test]
        fn download_save_copies_only_private_observed_source_and_never_replays() {
            let root = temp();
            let mut host = host(root.path(), config());
            host.shared.0.lock().unwrap().diagnostic_protocol = true;
            let source = root.path().join("source-private-name.txt");
            let output = root.path().join("saved.txt");
            fs::write(&source, b"download fixture").unwrap();
            let mut req = request("save-download", "save_download");
            req["arguments"] =
                json!({"download_token":"opaque","output_pc":"main","output_path":output});
            let shared = host.shared.clone();
            let conf = host.config.clone();
            let result=host.handle(req.clone(),|wire| {
                assert_eq!(wire["private_export_protocol"],"download_save_v1");assert_eq!(wire["expected_generation"],"generation1");
                receive(&shared,&conf,json!({"request_id":wire["request_id"],"generation":"generation1","diagnostic_token":wire["diagnostic_token"],"result":{"download_save_source":{"path":source,"size":16,"download_id":7,"basename":"source-private-name.txt","start_time":"fixture"}}}))
            }).unwrap();
            assert_eq!(result["result"]["saved"], true);
            assert_eq!(fs::read(output).unwrap(), b"download fixture");
            assert!(source.exists());
            assert!(!result.to_string().contains("source-private-name"));
            assert!(
                !fs::read_to_string(&host.journal)
                    .unwrap()
                    .contains("source-private-name")
            );
            assert_eq!(
                host.handle(req, |_| panic!("must not replay file copy"))
                    .unwrap()["cached"],
                true
            );
        }
        fn dispatch(host: &mut Host, request: Value, result: Value) -> Value {
            let shared = host.shared.clone();
            let native_config = host.config.clone();
            host.handle(request, |message| {
                receive(
                    &shared,
                    &native_config,
                    json!({"request_id":message["request_id"],"result":result}),
                )
            })
            .unwrap()
        }
        #[test]
        fn fingerprints_keep_python_ascii_sorted_and_float_format() {
            let input = json!({"name":"click","arguments":{"b":[1e-7,"é","😀","\u{7f}"],"a":1.0}});
            let mut encoded = String::new();
            canonical(&input, &mut encoded);
            assert_eq!(
                encoded,
                r#"{"arguments": {"a": 1.0, "b": [1e-07, "\u00e9", "\ud83d\ude00", "\u007f"]}, "name": "click"}"#
            );
            for (value, expected) in [
                (1e-4, "0.0001"),
                (1e-5, "1e-05"),
                (1e16, "1e+16"),
                (-0.0, "-0.0"),
            ] {
                let mut encoded = String::new();
                canonical(&json!(value), &mut encoded);
                assert_eq!(encoded, expected);
            }
            assert_eq!(
                fingerprint("click", &input["arguments"]),
                format!("{:x}", Sha256::digest(encoded.as_bytes()))
            );
            assert_eq!(
                fingerprint("click", &json!({"b":2,"a":1})),
                fingerprint("click", &json!({"a":1,"b":2}))
            );
        }
        #[test]
        fn private_fields_never_enter_cache_journal_or_error_text() {
            let root = temp();
            let mut host = host(root.path(), config());
            let mut capture = request("private-capture-test", "private_capture");
            capture["arguments"] =
                json!({"secret_id":"synthetic","expected_origin":"https://example.com"});
            let response = dispatch(
                &mut host,
                capture.clone(),
                json!({"origin":"https://example.com","private_value":"SECRET-FIXTURE","extra":"SECRET-FIXTURE"}),
            );
            assert_eq!(response["result"]["captured"], true);
            assert!(!response.to_string().contains("SECRET-FIXTURE"));
            let cached = host.handle(capture, |_| panic!("must not replay")).unwrap();
            assert!(!cached.to_string().contains("SECRET-FIXTURE"));
            let mut fill = request("private-fill-test", "private_fill");
            fill["arguments"] =
                json!({"secret_id":"synthetic","expected_origin":"https://example.com"});
            let shared = host.shared.clone();
            let cfg = host.config.clone();
            let result = host
                .handle(fill, |out| {
                    assert_eq!(out["private_export_protocol"], "private_field_v1");
                    assert_eq!(out["arguments"]["private_value"], "SECRET-FIXTURE");
                    receive(
                        &shared,
                        &cfg,
                        json!({"request_id":out["request_id"],"error":"SECRET-FIXTURE"}),
                    )
                })
                .unwrap();
            assert!(!result.to_string().contains("SECRET-FIXTURE"));
            assert!(
                !fs::read_to_string(&host.journal)
                    .unwrap()
                    .contains("SECRET-FIXTURE")
            );
        }

        #[test]
        fn active_status_clears_after_pre_dispatch_preparation_failure() {
            let root = temp();
            let mut host = host(root.path(), config());
            let request = request("failed-preparation", "private_import");
            assert!(
                host.handle(request, |_| panic!("invalid private action dispatched"))
                    .is_err()
            );
            assert!(host.status.lock().unwrap().active.is_none());
            assert!(!root.path().join("requests.jsonl").exists());
            let response =
                status_response(&host.status, &host.shared, "failed-preparation").unwrap();
            assert_eq!(response["state"], "unknown");
            assert!(
                response["observation"]
                    .as_str()
                    .unwrap()
                    .contains("may still be queued")
            );
        }

        #[test]
        fn mutation_dedup_generation_conflict_and_crash_recovery() {
            let root = temp();
            let mut host = host(root.path(), config());
            let request = request("stable", "open_script_manager");
            let mut sends = 0;
            let shared = host.shared.clone();
            let native_config = host.config.clone();
            let first = host
                .handle(request.clone(), |message| {
                    sends += 1;
                    receive(
                        &shared,
                        &native_config,
                        json!({"request_id":message["request_id"],"result":{"tabs":[]}}),
                    )
                })
                .unwrap();
            assert_eq!(first["state"], "completed");
            assert_eq!(sends, 1);
            let status = host
                .handle(json!({"operation":"status","request_id":"stable"}), |_| {
                    panic!("status dispatched")
                })
                .unwrap();
            assert_eq!(status["result"], first["result"]);
            assert_eq!(status["cached"], true);
            let cached = host
                .handle(request.clone(), |_| panic!("duplicate dispatched"))
                .unwrap();
            assert_eq!(cached["cached"], true);
            let mut conflict = request.clone();
            conflict["arguments"] = json!({"changed":true});
            assert!(
                host.handle(conflict, |_| panic!("conflict dispatched"))
                    .is_err()
            );
            let mut stale = super::tests::request("stale", "click");
            stale["expected_generation"] = json!("old");
            let value = host.handle(stale, |_| panic!("stale dispatched")).unwrap();
            assert_eq!(value["state"], "generation_mismatch");
            assert_eq!(value["dispatched"], false);
            let journal = fs::read_to_string(root.path().join("requests.jsonl")).unwrap();
            assert!(!journal.contains("target_token"));
            assert!(!journal.contains("tabs"));
            drop(host);
            let mut recovered = super::tests::host(root.path(), config());
            let status = recovered
                .handle(json!({"operation":"status","request_id":"stable"}), |_| {
                    panic!("status dispatched")
                })
                .unwrap();
            assert_eq!(status["state"], "completed");
            assert!(status.get("result").is_none());
            let value = recovered
                .handle(request, |_| panic!("recovered action replayed"))
                .unwrap();
            assert_eq!(value["state"], "completed");
            assert_eq!(value["reconcile_read_only"], true);
        }
        #[test]
        fn download_status_is_readonly_generation_bound_and_not_journaled() {
            assert!(readonly("download_status", &json!({})));
            let root = temp();
            let mut host = host(root.path(), config());
            let mut stale = request("downloads-stale", "download_status");
            stale["expected_generation"] = json!("old");
            let denied = host
                .handle(stale, |_| panic!("stale download read dispatched"))
                .unwrap();
            assert_eq!(denied["state"], "generation_mismatch");
            let current = request("downloads-current", "download_status");
            let expected = current["expected_generation"].clone();
            let shared = host.shared.clone();
            let native_config = host.config.clone();
            let result = host.handle(current.clone(), |message| {
                assert_eq!(message["expected_generation"], expected);
                receive(&shared, &native_config, json!({"request_id":message["request_id"],"result":{"downloads":[],"search_limit_reached":false}}))
            }).unwrap();
            assert_eq!(result["state"], "completed");
            assert_eq!(
                host.handle(current, |_| panic!("cached read dispatched"))
                    .unwrap()["cached"],
                true
            );
            assert!(host.status.lock().unwrap().seen.is_empty());
            let journal = root.path().join("requests.jsonl");
            assert!(!journal.exists() || fs::read_to_string(journal).unwrap().is_empty());
        }

        #[test]
        fn reads_are_ephemeral_bounded_and_report_identity() {
            let root = temp();
            let mut host = host(root.path(), config());
            let status = dispatch(
                &mut host,
                request("status", "bridge_status"),
                json!({"build":"fixture"}),
            );
            assert_eq!(status["result"]["profile_id"], "original-profile");
            assert_eq!(status["result"]["profile_id_pinned"], false);
            assert_eq!(
                status["result"]["native_profile"]["profile_directory_verified"],
                false
            );
            for name in READ_ONLY {
                let request = request(name, name);
                assert_eq!(
                    dispatch(&mut host, request.clone(), json!({}))["state"],
                    "completed"
                );
                assert_eq!(
                    host.handle(request, |_| panic!("read replayed")).unwrap()["cached"],
                    true
                );
            }
            assert!(!root.path().join("requests.jsonl").exists());
            assert_eq!(
                host.handle(
                    json!({"operation":"status","request_id":"snapshot"}),
                    |_| panic!()
                )
                .unwrap()["state"],
                "completed"
            );
            for i in 0..40 {
                dispatch(
                    &mut host,
                    request(&format!("read-{i}"), "list_tabs"),
                    json!({}),
                );
            }
            assert_eq!(host.status.lock().unwrap().reads.entries.len(), 32);
            assert!(
                !host
                    .status
                    .lock()
                    .unwrap()
                    .reads
                    .entries
                    .contains_key("snapshot")
            );
            assert_eq!(
                host.handle(
                    json!({"operation":"status","request_id":"snapshot"}),
                    |_| panic!("status dispatched")
                )
                .unwrap()["state"],
                "unknown"
            );
            assert!(!root.path().join("requests.jsonl").exists());
        }
        #[test]
        fn legacy_large_ledger_is_not_truncated_and_admits_new_actions() {
            let root = temp();
            let ledger=(0..4096).map(|n|format!("{}\n",json!({"request_id":format!("old-{n}"),"fingerprint":"old","state":"completed","name":"list_tabs"}))).collect::<String>();
            fs::write(root.path().join("requests.jsonl"), &ledger).unwrap();
            let mut host = host(root.path(), config());
            dispatch(&mut host, request("new-read", "list_tabs"), json!({}));
            assert_eq!(fs::read_to_string(&host.journal).unwrap(), ledger);
            dispatch(&mut host, request("new-write", "click"), json!({}));
            assert!(
                fs::read_to_string(&host.journal)
                    .unwrap()
                    .starts_with(&ledger)
            );
            assert_eq!(host.status.lock().unwrap().seen.len(), 4097);
        }
        #[test]
        fn phase_ack_is_not_completion_and_late_reply_keeps_unknown_mutation() {
            let root = temp();
            let mut host = host(root.path(), config());
            host.shared.0.lock().unwrap().diagnostic_protocol = true;
            host.response_timeout = Duration::from_millis(2);
            let shared = host.shared.clone();
            let conf = host.config.clone();
            let mut wire = Value::Null;
            let req = request("phases-late", "click");
            let result = host.handle(req.clone(), |outbound| {
                wire = outbound.clone();
                receive(&shared, &conf, json!({"request_id":outbound["request_id"],"generation":"generation1","diagnostic_token":outbound["diagnostic_token"],"diagnostic_phase":"received","result":"SECRET"}))?;
                Ok(())
            }).unwrap();
            assert_eq!(result["state"], "outcome_unknown");
            let before = status_response(&host.status, &host.shared, "phases-late").unwrap();
            assert_eq!(before["diagnostics"]["extension"][0]["phase"], "received");
            assert!(before["diagnostics"]["reply"].is_null());
            let journal = fs::read_to_string(&host.journal).unwrap();
            receive(&host.shared, &host.config, json!({"request_id":"phases-late","generation":"generation1","diagnostic_token":wire["diagnostic_token"],"result":{"password":"SECRET","text":"PRIVATE DOM"}})).unwrap();
            let after = status_response(&host.status, &host.shared, "phases-late").unwrap();
            assert_eq!(after["state"], "outcome_unknown");
            assert_eq!(after["diagnostics"]["reply"]["kind"], "result");
            assert_eq!(after["diagnostics"]["reply"]["late"], true);
            assert_eq!(after["diagnostics"]["reply"]["payload_retained"], false);
            assert!(!after.to_string().contains("SECRET"));
            assert!(!after.to_string().contains("PRIVATE DOM"));
            assert_eq!(fs::read_to_string(&host.journal).unwrap(), journal);
            assert_eq!(
                host.handle(req, |_| panic!("unknown mutation replayed"))
                    .unwrap()["state"],
                "outcome_unknown"
            );
        }
        #[test]
        fn correlated_final_rejects_wrong_token_generation_and_bare_reply() {
            let root = temp();
            let mut host = host(root.path(), config());
            host.shared.0.lock().unwrap().diagnostic_protocol = true;
            let shared = host.shared.clone();
            let conf = host.config.clone();
            let result = host.handle(request("fenced", "snapshot"), |wire| {
                for message in [json!({"request_id":"fenced","result":"BARE"}),json!({"request_id":"fenced","generation":"generation1","diagnostic_token":"wrong","result":"WRONG"}),json!({"request_id":"fenced","generation":"old","diagnostic_token":wire["diagnostic_token"],"result":"OLD"})] { receive(&shared, &conf, message)?; }
                assert!(shared.0.lock().unwrap().pending.as_ref().unwrap().response.0.lock().unwrap().is_none());
                receive(&shared, &conf, json!({"request_id":"fenced","generation":"generation1","diagnostic_token":wire["diagnostic_token"],"result":{"ok":true}}))
            }).unwrap();
            assert_eq!(result["result"]["ok"], true);
            let status = status_response(&host.status, &host.shared, "fenced").unwrap();
            assert_eq!(status["diagnostics"]["reply"]["late"], false);
        }
        #[test]
        fn legacy_native_diagnostics_do_not_invent_correlated_receipts() {
            let root = temp();
            let mut host = host(root.path(), config());
            let result = dispatch(&mut host, request("legacy", "snapshot"), json!({"ok":true}));
            assert_eq!(result["state"], "completed");
            let status = status_response(&host.status, &host.shared, "legacy").unwrap();
            assert_eq!(status["diagnostics"]["correlated_extension"], false);
            assert!(status["diagnostics"]["reply"].is_null());
            assert_eq!(status["diagnostics"]["native_terminal"], "completed");
        }

        #[test]
        fn pointer_moves_are_durable_mutations_and_never_replayed() {
            let root = temp();
            let mut host = host(root.path(), config());
            for name in ["move", "move_at"] {
                let request = request(name, name);
                assert_eq!(
                    dispatch(&mut host, request.clone(), json!({"moved":true}))["state"],
                    "completed"
                );
                assert_eq!(
                    host.handle(request, |_| panic!("pointer move replayed"))
                        .unwrap()["cached"],
                    true
                );
                assert!(host.status.lock().unwrap().seen.contains_key(name));
            }
            assert!(root.path().join("requests.jsonl").exists());
        }
        #[test]
        fn uncertain_actions_are_cached_and_never_redispatched_after_restart() {
            let root = temp();
            let mut host = host(root.path(), config());
            host.response_timeout = Duration::from_millis(2);
            let request = request("uncertain", "click");
            let mut sends = 0;
            assert_eq!(
                host.handle(request.clone(), |_| {
                    sends += 1;
                    Ok(())
                })
                .unwrap()["state"],
                "outcome_unknown"
            );
            assert_eq!(sends, 1);
            assert_eq!(
                host.handle(request.clone(), |_| panic!("uncertain replayed"))
                    .unwrap()["cached"],
                true
            );
            drop(host);
            let mut recovered = super::tests::host(root.path(), config());
            let result = recovered
                .handle(request, |_| panic!("uncertain replayed after restart"))
                .unwrap();
            assert_eq!(result["state"], "outcome_unknown");
            assert_eq!(result["reconcile_read_only"], true);
        }
        #[test]
        fn saved_profile_pin_controls_actions_while_os_identity_is_diagnostic() {
            let root = temp();
            let mut host = host(
                root.path(),
                json!({"extension_id":"test","expected_user_data_dir":"/original/profile","expected_profile_id":"original-profile"}),
            );
            let status = dispatch(&mut host, request("status", "bridge_status"), json!({}));
            assert_eq!(status["result"]["profile_check"]["state"], "unverified");
            let result = dispatch(&mut host, request("list", "list_tabs"), json!({"tabs":[]}));
            assert_eq!(result["state"], "completed");
            let mismatched = temp();
            let config = json!({"extension_id":"test","expected_user_data_dir":"/original/profile","expected_profile_id":"original-profile"});
            let mut diagnostic_host = Host::new(
                mismatched.path(),
                config.clone(),
                json!({"browser_pid":40,"user_data_dir":"/different/startup/directory"}),
            )
            .unwrap();
            hello(
                &diagnostic_host.shared,
                &config,
                "generation1",
                "original-profile",
            );
            let status = dispatch(
                &mut diagnostic_host,
                request("status", "bridge_status"),
                json!({}),
            );
            assert_eq!(status["result"]["profile_check"]["state"], "mismatch");
            let result = dispatch(
                &mut diagnostic_host,
                request("click", "click"),
                json!({"dispatched":true}),
            );
            assert_eq!(result["state"], "completed");
            assert_eq!(result["result"]["dispatched"], true);
            let other = temp();
            let mut host = super::tests::host(
                other.path(),
                json!({"extension_id":"test","expected_profile_id":"original-profile"}),
            );
            hello(&host.shared, &host.config, "generation2", "other-profile");
            let status = dispatch(&mut host, request("status", "bridge_status"), json!({}));
            assert_eq!(status["result"]["profile_id_pinned"], true);
            assert_eq!(status["result"]["profile_id_matches"], false);
            let result = host
                .handle(request("click", "click"), |_| {
                    panic!("wrong profile dispatched")
                })
                .unwrap();
            assert_eq!(result["state"], "profile_mismatch");
        }
        #[test]
        fn changed_generation_cannot_publish_old_pending_success() {
            let root = temp();
            let mut host = host(root.path(), config());
            let shared = host.shared.clone();
            let native_config = host.config.clone();
            let result = host
                .handle(request("generation-change", "click"), |message| {
                    hello(&shared, &native_config, "generation2", "original-profile");
                    receive(
                        &shared,
                        &native_config,
                        json!({"request_id":message["request_id"],"result":{"success":true}}),
                    )
                })
                .unwrap();
            assert_eq!(result["state"], "outcome_unknown");
            assert_eq!(result["generation"], "generation2");
        }
        #[test]
        fn post_dispatch_journal_failure_remains_uncertain() {
            let root = temp();
            let mut host = host(root.path(), config());
            let shared = host.shared.clone();
            let native_config = host.config.clone();
            let journal = host.journal.clone();
            let backup = root.path().join("saved-journal");
            let result = host
                .handle(request("durability", "click"), |message| {
                    fs::rename(&journal, &backup).unwrap();
                    fs::create_dir(&journal).unwrap();
                    receive(
                        &shared,
                        &native_config,
                        json!({"request_id":message["request_id"],"result":{}}),
                    )
                })
                .unwrap();
            assert_eq!(result["state"], "outcome_unknown");
            assert_eq!(
                host.status.lock().unwrap().seen["durability"]["state"],
                "dispatched"
            );
            assert_eq!(
                host.handle(request("durability", "click"), |_| panic!(
                    "uncertain replayed"
                ))
                .unwrap()["cached"],
                true
            );
            fs::remove_dir(&journal).unwrap();
            fs::rename(backup, journal).unwrap();
            drop(host);
            let mut recovered = super::tests::host(root.path(), config());
            assert_eq!(
                recovered
                    .handle(request("durability", "click"), |_| panic!())
                    .unwrap()["state"],
                "dispatched"
            );
        }
        #[test]
        fn wrong_hello_and_corrupt_journal_fail_closed() {
            let root = temp();
            let host = host(root.path(), config());
            assert!(
                receive(
                    &host.shared,
                    &host.config,
                    json!({"hello":true,"extension_id":"other","generation":"new"})
                )
                .is_err()
            );
            assert_eq!(host.generation(), "generation1");
            assert!(receive(&host.shared, &host.config, json!([])).is_err());
            fs::write(
                root.path().join("requests.jsonl"),
                "{\"request_id\":\"partial",
            )
            .unwrap();
            assert!(Host::new(root.path(), config(), json!({})).is_err());
        }
    }
}
#[cfg(unix)]
pub use unix::{dispatch, start};
