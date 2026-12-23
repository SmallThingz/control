//! Explicit non-Linux fallback; no desktop commands or file access occur here.
use serde::{Deserialize, Serialize};
use serde_json::Value;
use std::path::{Path, PathBuf};

#[derive(Clone, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct CuaRequest {
    pub request_id: String,
    #[serde(default)]
    pub expected_active_window: Option<String>,
    pub actions: Vec<Action>,
}
#[derive(Clone, Serialize, Deserialize)]
#[serde(tag = "action", rename_all = "snake_case", deny_unknown_fields)]
pub enum Action {
    Status,
    Screenshot {
        #[serde(default)]
        output: Option<String>,
    },
    Move {
        x: f64,
        y: f64,
        #[serde(default)]
        space: Space,
        #[serde(default)]
        frame_id: Option<String>,
    },
    Click {
        x: f64,
        y: f64,
        #[serde(default)]
        button: Button,
        #[serde(default)]
        space: Space,
        #[serde(default)]
        frame_id: Option<String>,
    },
    Key {
        key: String,
        #[serde(default)]
        modifiers: Vec<String>,
    },
    TypeText {
        text: String,
    },
    Scroll {
        x: f64,
        y: f64,
        #[serde(default)]
        dx: i32,
        dy: i32,
        #[serde(default)]
        space: Space,
        #[serde(default)]
        frame_id: Option<String>,
    },
    Wait {
        milliseconds: u64,
    },
}
#[derive(Clone, Copy, Default, Serialize, Deserialize, PartialEq)]
#[serde(rename_all = "snake_case")]
pub enum Space {
    #[default]
    Logical,
    Screenshot,
}
#[derive(Clone, Copy, Default, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum Button {
    #[default]
    Left,
    Right,
    Middle,
}

const UNSUPPORTED: &str = "Computer use is unsupported on this platform; cua requires the connected native Linux Hyprland desktop";

pub fn parse_request(_bytes: &[u8]) -> Result<CuaRequest, String> {
    Err(UNSUPPORTED.into())
}
pub fn execute(_request: CuaRequest) -> Result<Value, String> {
    Err(UNSUPPORTED.into())
}
pub fn execute_native(_request: CuaRequest) -> Result<Value, String> {
    Err(UNSUPPORTED.into())
}
pub fn mapped_screenshot(_path: &str) -> Result<PathBuf, String> {
    Err(UNSUPPORTED.into())
}
pub fn host_file(_request_path: &Path, _response_path: &Path) -> Result<(), String> {
    Err(UNSUPPORTED.into())
}
