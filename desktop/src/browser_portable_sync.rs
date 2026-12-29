//! Private authenticated extension-to-Centeral adapter. The GPL SDK stays in
//! the separately packaged Centeral helper; Control owns the portable model.
use base64::{Engine, engine::general_purpose::STANDARD};
use serde_json::{Value, json};
use std::process::Stdio;
use tokio::{
    io::{AsyncReadExt, AsyncWriteExt},
    process::{Child, ChildStdin, ChildStdout, Command},
    time::{Duration, timeout},
};
const CHUNK: usize = control_core::portable_sync::CHUNK_BYTES;
const COMMAND_HEADER: usize = 4096;
const RESPONSE_HEADER: usize = 12 * 1024;
type Result<T> = std::result::Result<T, &'static str>;

struct Helper {
    child: Child,
    input: ChildStdin,
    output: ChildStdout,
}
impl Helper {
    fn start() -> Result<Self> {
        let mut command = Command::new("/usr/bin/centeral-control-sync");
        command.env_clear();
        for name in [
            "HOME",
            "XDG_RUNTIME_DIR",
            "XDG_CONFIG_HOME",
            "XDG_DATA_HOME",
        ] {
            if let Some(value) = std::env::var_os(name) {
                command.env(name, value);
            }
        }
        let mut child = command
            .stdin(Stdio::piped())
            .stdout(Stdio::piped())
            .stderr(Stdio::null())
            .kill_on_drop(true)
            .spawn()
            .map_err(|_| "Centeral sync helper unavailable")?;
        let input = child
            .stdin
            .take()
            .ok_or("Centeral sync helper unavailable")?;
        let output = child
            .stdout
            .take()
            .ok_or("Centeral sync helper unavailable")?;
        Ok(Self {
            child,
            input,
            output,
        })
    }
    async fn exchange(&mut self, header: Value, raw: &[u8]) -> Result<(Value, Vec<u8>)> {
        let header = serde_json::to_vec(&header).map_err(|_| "Invalid Centeral sync request")?;
        if header.is_empty() || header.len() > COMMAND_HEADER || raw.len() > CHUNK {
            return Err("Centeral sync frame too large");
        }
        let result = timeout(Duration::from_secs(40), async {
            self.input.write_u32(header.len() as u32).await?;
            self.input.write_all(&header).await?;
            self.input.write_u32(raw.len() as u32).await?;
            self.input.write_all(raw).await?;
            self.input.flush().await?;
            let n = self.output.read_u32().await? as usize;
            if n == 0 || n > RESPONSE_HEADER {
                return Err(std::io::Error::other("header"));
            }
            let mut head = vec![0; n];
            self.output.read_exact(&mut head).await?;
            let value: Value = serde_json::from_slice(&head).map_err(std::io::Error::other)?;
            let n = self.output.read_u32().await? as usize;
            if n > CHUNK {
                return Err(std::io::Error::other("payload"));
            }
            let mut raw = vec![0; n];
            self.output.read_exact(&mut raw).await?;
            Ok::<_, std::io::Error>((value, raw))
        })
        .await
        .map_err(|_| "Centeral sync outcome unknown")?;
        result.map_err(|_| "Centeral sync outcome unknown")
    }
    async fn finish(mut self) -> Result<()> {
        let status = timeout(Duration::from_secs(5), self.child.wait())
            .await
            .map_err(|_| "Centeral sync helper unavailable")?
            .map_err(|_| "Centeral sync helper unavailable")?;
        if !status.success() {
            return Err("Centeral sync helper unavailable");
        }
        Ok(())
    }
}
#[derive(Default)]
pub(crate) struct Session {
    helper: Option<Helper>,
}
fn exact(value: &Value, fields: &[&str]) -> bool {
    value
        .as_object()
        .is_some_and(|o| o.len() == fields.len() && fields.iter().all(|f| o.contains_key(*f)))
}
fn hex(value: &str) -> bool {
    value.len() == 64
        && value
            .bytes()
            .all(|b| b.is_ascii_digit() || (b'a'..=b'f').contains(&b))
}
impl Session {
    /// This route is not an MCP/browser action. Only the authenticated
    /// extension worker's manager-owned sync request enters this channel.
    pub(crate) async fn command(&mut self, command: Value) -> Result<Value> {
        let op = command
            .get("op")
            .and_then(Value::as_str)
            .ok_or("Invalid Centeral sync request")?;
        if op == "plan" {
            if !exact(&command, &["op", "request"]) {
                return Err("Invalid portable plan");
            }
            return control_core::portable_sync::plan(command["request"].clone());
        }
        let (header, bytes, write) = match op {
            "bind" if exact(&command, &["op", "expected_account"]) => {
                if self.helper.is_some()
                    || (!command["expected_account"].is_null()
                        && !command["expected_account"].as_str().is_some_and(hex))
                {
                    return Err("Invalid Centeral sync owner");
                }
                self.helper = Some(Helper::start()?);
                (
                    json!({"kind":"bind","expected_account":command["expected_account"]}),
                    Vec::new(),
                    false,
                )
            }
            "read" if exact(&command, &["op", "key"]) && (command["key"].as_str().is_some()) => (
                json!({"kind":"read","key":command["key"]}),
                Vec::new(),
                false,
            ),
            "write" if exact(&command, &["op", "key", "data"]) && command["key"].is_string() => {
                let encoded = command["data"]
                    .as_str()
                    .ok_or("Invalid Centeral sync payload")?;
                if encoded.len() > CHUNK.div_ceil(3) * 4 {
                    return Err("Centeral sync frame too large");
                }
                let bytes = STANDARD
                    .decode(encoded)
                    .map_err(|_| "Invalid Centeral sync payload")?;
                if bytes.len() > CHUNK {
                    return Err("Centeral sync frame too large");
                }
                (json!({"kind":"write","key":command["key"]}), bytes, true)
            }
            "close" if exact(&command, &["op"]) => (json!({"kind":"close"}), Vec::new(), false),
            _ => return Err("Invalid Centeral sync request"),
        };
        let response = self
            .helper
            .as_mut()
            .ok_or("Centeral sync not bound")?
            .exchange(header, &bytes)
            .await;
        let (value, raw) = match response {
            Ok(value) => value,
            Err(error) => {
                self.helper.take();
                // Once a write was sent, uncertain transport is not a
                // rejection or permission to replay the old mutation.
                if write {
                    return Ok(json!({"kind":"written","status":"unknown"}));
                }
                return Err(error);
            }
        };
        match (op, value.get("kind").and_then(Value::as_str)) {
            ("bind", Some("bound"))
                if raw.is_empty()
                    && exact(
                        &value,
                        &["kind", "account", "local_device", "active_devices"],
                    ) =>
            {
                Ok(value)
            }
            ("read", Some("value"))
                if exact(&value, &["kind", "found"])
                    && value["found"].is_boolean()
                    && (value["found"] == true || raw.is_empty()) =>
            {
                Ok(json!({"kind":"value","found":value["found"],"data":STANDARD.encode(raw)}))
            }
            ("write", Some("written"))
                if raw.is_empty()
                    && exact(&value, &["kind", "status"])
                    && matches!(
                        value["status"].as_str(),
                        Some("applied" | "rejected" | "unknown")
                    ) =>
            {
                if value["status"] != "applied" {
                    self.helper.take();
                }
                Ok(value)
            }
            ("close", Some("closed")) if raw.is_empty() && exact(&value, &["kind"]) => {
                if let Some(helper) = self.helper.take() {
                    helper.finish().await?;
                }
                Ok(value)
            }
            _ => {
                self.helper.take();
                if write {
                    Ok(json!({"kind":"written","status":"unknown"}))
                } else {
                    Err("Centeral sync unavailable or owner changed")
                }
            }
        }
    }
}
