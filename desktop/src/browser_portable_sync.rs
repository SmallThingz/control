// SPDX-License-Identifier: MIT
//! Retained authenticated extension sync; direct library only, one worker.
use crate::portable_direct::{self, CHUNK, Written};
use base64::{Engine, engine::general_purpose::STANDARD};
use serde_json::{Value, json};
use std::sync::Arc;
mod native;
pub(crate) use native::Cancellation;
type Result<T> = std::result::Result<T, &'static str>;
pub(crate) struct Session(portable_direct::Session<native::NativeTransport>);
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
    pub(crate) fn new(cancel: Arc<Cancellation>) -> Self {
        Self(portable_direct::Session::new(native::NativeTransport(
            cancel,
        )))
    }
    pub(crate) fn command(&mut self, command: Value) -> Result<Value> {
        let op = command
            .get("op")
            .and_then(Value::as_str)
            .ok_or("Invalid MySync portable request")?;
        match op {
            "plan" if exact(&command, &["op", "request"]) => {
                control_core::portable_sync::plan(command["request"].clone())
            }
            "bind" if exact(&command, &["op", "expected_account"]) => {
                let expected = &command["expected_account"];
                if !expected.is_null() && !expected.as_str().is_some_and(hex) {
                    return Err("Invalid MySync portable account");
                }
                let bound = self.0.bind(expected.as_str())?;
                Ok(
                    json!({"kind":"bound","account":bound.account,"local_device":bound.local_device,"active_devices":bound.active_devices}),
                )
            }
            "read" if exact(&command, &["op", "key"]) => {
                let key = command["key"]
                    .as_str()
                    .ok_or("Invalid MySync portable key")?;
                let result = self.0.read(key)?;
                Ok(
                    json!({"kind":"value","found":result.is_some(),"data":STANDARD.encode(result.unwrap_or_default())}),
                )
            }
            "write" if exact(&command, &["op", "key", "data"]) => {
                let key = command["key"]
                    .as_str()
                    .ok_or("Invalid MySync portable key")?;
                let encoded = command["data"]
                    .as_str()
                    .ok_or("Invalid MySync portable payload")?;
                if encoded.len() > CHUNK.div_ceil(3) * 4 {
                    return Err("MySync portable chunk exceeds bound");
                }
                let bytes = STANDARD
                    .decode(encoded)
                    .map_err(|_| "Invalid MySync portable payload")?;
                if bytes.len() > CHUNK {
                    return Err("MySync portable chunk exceeds bound");
                }
                let status = match self.0.write(key, &bytes)? {
                    Written::Applied => "applied",
                    Written::Rejected => "rejected",
                    Written::Unknown => "unknown",
                };
                Ok(json!({"kind":"written","status":status}))
            }
            "close" if exact(&command, &["op"]) => {
                self.0.close()?;
                Ok(json!({"kind":"closed"}))
            }
            _ => Err("Invalid MySync portable request"),
        }
    }
}
