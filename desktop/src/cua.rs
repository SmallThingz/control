//! Typed Rust CUA action REPL for the existing native Hyprland desktop.
//! No shell evaluation, browser launch, clipboard access or password-store API.
use serde::{Deserialize, Serialize};
use serde_json::{Value, json};
use sha2::{Digest, Sha256};
use std::{
    fs::{self, File, OpenOptions},
    io::{Read, Write},
    path::{Path, PathBuf},
    process::{Command, Stdio},
    thread,
    time::{Duration, Instant},
};

const MAX_REQUEST: usize = 256 * 1024;
const MAX_IMAGE: u64 = 5 * 1024 * 1024;
const MAX_COMMAND_OUTPUT: u64 = 1024 * 1024;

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
#[derive(Clone, Serialize, Deserialize, PartialEq, Debug)]
pub struct MonitorGeometry {
    pub output: String,
    pub x: f64,
    pub y: f64,
    pub logical_width: f64,
    pub logical_height: f64,
    pub scale: f64,
    pub transform: i64,
}
#[derive(Clone, Serialize, Deserialize)]
struct Capture {
    frame_id: String,
    path: String,
    width: u32,
    height: u32,
    monitor: MonitorGeometry,
}
#[derive(Serialize, Deserialize)]
struct Receipt {
    fingerprint: String,
    response: Value,
}

fn safe_id(s: &str) -> bool {
    !s.is_empty()
        && s.len() <= 96
        && s.bytes()
            .all(|b| b.is_ascii_alphanumeric() || b"_-".contains(&b))
}
fn safe_frame_id(s: &str) -> bool {
    !s.is_empty()
        && s.len() <= 112
        && s.bytes()
            .all(|b| b.is_ascii_alphanumeric() || b"_-".contains(&b))
}
fn safe_window(s: &str) -> bool {
    s.starts_with("0x")
        && s.len() > 2
        && s.len() <= 34
        && s[2..].bytes().all(|b| b.is_ascii_hexdigit())
}
fn home() -> PathBuf {
    std::env::var_os("HOME")
        .map(PathBuf::from)
        .unwrap_or_else(|| PathBuf::from("/home/a"))
}
fn state_dir() -> PathBuf {
    crate::storage_paths::config_root(&home()).join("cua")
}
fn native_session_available() -> bool {
    let Some(signature) = std::env::var_os("HYPRLAND_INSTANCE_SIGNATURE") else {
        return false;
    };
    let runtime = std::env::var_os("XDG_RUNTIME_DIR")
        .map(PathBuf::from)
        .unwrap_or_else(|| PathBuf::from("/run/user/1000"));
    runtime
        .join("hypr")
        .join(signature)
        .join(".socket.sock")
        .exists()
}
fn fingerprint(request: &CuaRequest) -> Result<String, String> {
    Ok(format!(
        "{:x}",
        Sha256::digest(serde_json::to_vec(request).map_err(|e| e.to_string())?)
    ))
}
fn err(s: impl ToString) -> String {
    s.to_string()
}
fn private_dir(p: &Path) -> Result<(), String> {
    for part in p.ancestors() {
        if let Ok(m) = fs::symlink_metadata(part) {
            if m.file_type().is_symlink() {
                return Err("CUA private directory must not follow symlinks".into());
            }
        }
    }
    fs::create_dir_all(p).map_err(err)?;
    if !fs::symlink_metadata(p).map_err(err)?.is_dir() {
        return Err("CUA private path is not a directory".into());
    }
    #[cfg(unix)]
    {
        use std::os::unix::fs::PermissionsExt;
        fs::set_permissions(p, fs::Permissions::from_mode(0o700)).map_err(err)?;
    }
    Ok(())
}
fn create_private(p: &Path) -> Result<File, String> {
    let mut o = OpenOptions::new();
    o.write(true).create_new(true);
    #[cfg(unix)]
    {
        use std::os::unix::fs::OpenOptionsExt;
        o.mode(0o600).custom_flags(libc::O_NOFOLLOW);
    }
    o.open(p).map_err(err)
}
fn sync_parent(p: &Path) -> Result<(), String> {
    #[cfg(unix)]
    {
        File::open(p.parent().ok_or("CUA file has no parent directory")?)
            .map_err(err)?
            .sync_all()
            .map_err(err)?;
    }
    Ok(())
}
fn write_new_json(p: &Path, v: &impl Serialize) -> Result<(), String> {
    let data = serde_json::to_vec(v).map_err(err)?;
    let mut f = create_private(p)?;
    f.write_all(&data).map_err(err)?;
    f.sync_all().map_err(err)?;
    sync_parent(p)
}
fn read_json<T: for<'de> Deserialize<'de>>(p: &Path) -> Result<T, String> {
    let mut options = OpenOptions::new();
    options.read(true);
    #[cfg(unix)]
    {
        use std::os::unix::fs::OpenOptionsExt;
        options.custom_flags(libc::O_NOFOLLOW);
    }
    let f = options.open(p).map_err(err)?;
    let mut bytes = Vec::new();
    f.take((MAX_REQUEST * 8 + 1) as u64)
        .read_to_end(&mut bytes)
        .map_err(err)?;
    if bytes.len() > MAX_REQUEST * 8 {
        return Err("CUA receipt exceeds limit".into());
    }
    serde_json::from_slice(&bytes).map_err(|_| "Invalid CUA receipt".into())
}
fn verify_started(path: &Path, fp: &str) -> Result<(), String> {
    let old: Value = read_json(path)?;
    if old.get("fingerprint").and_then(Value::as_str) != Some(fp) {
        return Err("request_id already belongs to different actions".into());
    }
    Ok(())
}
const KEY_EVENT_DELAY_MS: u64 = 12;
const TYPE_EVENT_DELAY_MS: u64 = 8;
const MAX_TEXT_BYTES: usize = 512;

fn validate_text(text: &str) -> Result<(), String> {
    if text.is_empty()
        || text.len() > MAX_TEXT_BYTES
        || !text.bytes().all(|b| (32..=126).contains(&b))
    {
        return Err("type_text supports 1-512 printable US ASCII bytes; use separate guarded key actions for Tab/Return. Unicode and control characters are unsupported".into());
    }
    Ok(())
}
fn raw_keycode(key: &str) -> Option<u16> {
    let lower = key.to_ascii_lowercase();
    Some(match lower.as_str() {
        "a" => 30,
        "b" => 48,
        "c" => 46,
        "d" => 32,
        "e" => 18,
        "f" => 33,
        "g" => 34,
        "h" => 35,
        "i" => 23,
        "j" => 36,
        "k" => 37,
        "l" => 38,
        "m" => 50,
        "n" => 49,
        "o" => 24,
        "p" => 25,
        "q" => 16,
        "r" => 19,
        "s" => 31,
        "t" => 20,
        "u" => 22,
        "v" => 47,
        "w" => 17,
        "x" => 45,
        "y" => 21,
        "z" => 44,
        "0" => 11,
        "1" => 2,
        "2" => 3,
        "3" => 4,
        "4" => 5,
        "5" => 6,
        "6" => 7,
        "7" => 8,
        "8" => 9,
        "9" => 10,
        "return" | "enter" => 28,
        "escape" | "esc" => 1,
        "tab" => 15,
        "space" => 57,
        "backspace" => 14,
        "delete" => 111,
        "insert" => 110,
        "home" => 102,
        "end" => 107,
        "pageup" | "page_up" | "prior" => 104,
        "pagedown" | "page_down" | "next" => 109,
        "up" => 103,
        "down" => 108,
        "left" => 105,
        "right" => 106,
        "minus" => 12,
        "equal" => 13,
        "bracketleft" => 26,
        "bracketright" => 27,
        "semicolon" => 39,
        "apostrophe" => 40,
        "grave" => 41,
        "backslash" => 43,
        "comma" => 51,
        "period" => 52,
        "slash" => 53,
        "f1" => 59,
        "f2" => 60,
        "f3" => 61,
        "f4" => 62,
        "f5" => 63,
        "f6" => 64,
        "f7" => 65,
        "f8" => 66,
        "f9" => 67,
        "f10" => 68,
        "f11" => 87,
        "f12" => 88,
        _ => return None,
    })
}
fn key_plan(key: &str, modifiers: &[String]) -> Result<(Vec<String>, Vec<String>), String> {
    let key=raw_keycode(key).ok_or("Unsupported US physical key name; use letters/digits, navigation/edit keys, F1–F12 or named US punctuation")?;
    if modifiers.len() > 4 {
        return Err("At most four unique modifiers are supported".into());
    }
    let mut held = Vec::new();
    for modifier in modifiers {
        let code = match modifier.as_str() {
            "CTRL" => 29,
            "SHIFT" => 42,
            "ALT" => 56,
            "SUPER" => 125,
            _ => return Err("modifiers must be CTRL, SHIFT, ALT or SUPER".into()),
        };
        if held.contains(&code) {
            return Err("modifiers must be unique".into());
        }
        held.push(code);
    }
    let mut events: Vec<String> = held.iter().map(|code| format!("{code}:1")).collect();
    events.push(format!("{key}:1"));
    events.push(format!("{key}:0"));
    let mut release = vec![format!("{key}:0")];
    for code in held.iter().rev() {
        events.push(format!("{code}:0"));
        release.push(format!("{code}:0"));
    }
    Ok((events, release))
}
fn check_ydotool_keymap(devices: &Value) -> Result<usize, String> {
    let keyboards = devices
        .get("keyboards")
        .and_then(Value::as_array)
        .ok_or("Hyprland keyboard metadata unavailable")?;
    let mut count = 0;
    for keyboard in keyboards {
        let name = keyboard.get("name").and_then(Value::as_str).unwrap_or("");
        let known = name == "ydotoold-virtual-device"
            || name
                .strip_prefix("ydotoold-virtual-device-")
                .is_some_and(|s| !s.is_empty() && s.bytes().all(|b| b.is_ascii_digit()));
        if !known {
            continue;
        }
        count += 1;
        if keyboard.get("layout").and_then(Value::as_str) != Some("us")
            || keyboard.get("active_keymap").and_then(Value::as_str) != Some("English (US)")
            || keyboard.get("variant").and_then(Value::as_str) != Some("")
            || keyboard.get("options").and_then(Value::as_str) != Some("")
            || keyboard.get("capsLock").and_then(Value::as_bool) != Some(false)
        {
            return Err("ydotool keyboard is non-US, remapped or Caps Lock is active; no keyboard input dispatched".into());
        }
    }
    if count == 0 {
        return Err("No identified ydotool virtual keyboard; no keyboard input dispatched".into());
    }
    Ok(count)
}
fn require_ydotool_keymap(deadline: Instant) -> Result<(), String> {
    check_ydotool_keymap(&hypr_json("devices", deadline)?)?;
    Ok(())
}
fn release_only(events: Vec<String>) -> bool {
    let mut args = vec!["key".into(), format!("--key-delay={KEY_EVENT_DELAY_MS}")];
    args.extend(events);
    command("ydotool", &args, Instant::now() + Duration::from_secs(2)).is_ok()
}
fn input_error(error: String, released: bool) -> String {
    format!(
        "{error}; input outcome remains unknown; release-only cleanup {}; inspect before retrying",
        if released {
            "submitted"
        } else {
            "could not be confirmed"
        }
    )
}
fn text_release_events() -> Vec<String> {
    // Only keys the US ASCII typer can press, including its own Left Shift.
    // This fixed release-only set does not disclose the submitted text.
    (2u16..=13)
        .chain(16..=27)
        .chain(30..=53)
        .chain(std::iter::once(57))
        .map(|code| format!("{code}:0"))
        .collect()
}
fn validate(r: &CuaRequest) -> Result<(), String> {
    if !safe_id(&r.request_id) {
        return Err("request_id must be 1–96 ASCII letters, digits, _ or -".into());
    }
    if r.actions.is_empty() || r.actions.len() > 24 {
        return Err("actions must contain 1–24 typed actions".into());
    }
    let mut waits = 0;
    for a in &r.actions {
        if matches!(
            a,
            Action::Move { .. }
                | Action::Click { .. }
                | Action::Key { .. }
                | Action::TypeText { .. }
                | Action::Scroll { .. }
        ) && !r.expected_active_window.as_deref().is_some_and(safe_window)
        {
            return Err(
                "Every input batch requires expected_active_window from a fresh status/screenshot"
                    .into(),
            );
        }
        match a {
            Action::TypeText { text } => validate_text(text)?,
            Action::Key { key, modifiers } => {
                key_plan(key, modifiers)?;
            }
            Action::Wait { milliseconds } => {
                if *milliseconds > 2000 {
                    return Err("Each wait is limited to 2000 ms".into());
                }
                waits += milliseconds;
            }
            Action::Scroll { dx, dy, .. }
                if !(-30..=30).contains(dx) || !(-30..=30).contains(dy) =>
            {
                return Err("scroll dx/dy are wheel steps limited to -30..30".into());
            }
            Action::Screenshot { output: Some(s) }
                if s.is_empty() || s.len() > 128 || s.chars().any(char::is_control) =>
            {
                return Err("Invalid monitor output name".into());
            }
            _ => {}
        }
    }
    if waits > 8000 {
        return Err("Total waits are limited to 8000 ms".into());
    }
    Ok(())
}
fn command(program: &str, args: &[String], deadline: Instant) -> Result<Vec<u8>, String> {
    if Instant::now() >= deadline {
        return Err("CUA batch deadline reached; reconcile receipt before retrying input".into());
    }
    let mut child = Command::new(program)
        .args(args)
        .stdin(Stdio::null())
        .stdout(Stdio::piped())
        .stderr(Stdio::piped())
        .spawn()
        .map_err(|e| format!("{program} unavailable: {e}"))?;
    let stdout = child.stdout.take().ok_or("Missing command stdout")?;
    let stderr = child.stderr.take().ok_or("Missing command stderr")?;
    let out = thread::spawn(move || {
        let mut b = Vec::new();
        let _ = stdout.take(MAX_COMMAND_OUTPUT + 1).read_to_end(&mut b);
        b
    });
    let errors = thread::spawn(move || {
        let mut b = Vec::new();
        let _ = stderr.take(4097).read_to_end(&mut b);
        b
    });
    let limit = deadline.min(Instant::now() + Duration::from_secs(10));
    let status = loop {
        if let Some(s) = child.try_wait().map_err(err)? {
            break Some(s);
        }
        if Instant::now() >= limit {
            let _ = child.kill();
            let _ = child.wait();
            break None;
        }
        thread::sleep(Duration::from_millis(10));
    };
    let bytes = out.join().unwrap_or_default();
    let error = errors.join().unwrap_or_default();
    if status.is_none() {
        return Err(format!(
            "{program} timed out; input outcome may be unknown; inspect before retrying"
        ));
    }
    if !status.is_some_and(|s| s.success()) {
        return Err(format!(
            "{program} failed: {}",
            String::from_utf8_lossy(&error)
                .chars()
                .take(400)
                .collect::<String>()
        ));
    }
    if bytes.len() > MAX_COMMAND_OUTPUT as usize {
        return Err(format!("{program} output exceeds limit"));
    }
    Ok(bytes)
}
fn hypr_json(name: &str, deadline: Instant) -> Result<Value, String> {
    let bytes = command("hyprctl", &["-j".into(), name.into()], deadline)?;
    serde_json::from_slice(&bytes).map_err(|_| format!("hyprctl {name} did not return JSON"))
}
fn check_dispatch_reply(bytes: &[u8]) -> Result<(), String> {
    let reply = String::from_utf8_lossy(bytes);
    if reply.trim() == "ok" {
        return Ok(());
    }
    let detail = if reply.trim().is_empty() {
        "empty reply".into()
    } else {
        reply.trim().chars().take(400).collect::<String>()
    };
    Err(format!(
        "Hyprland did not acknowledge dispatch: {detail}; input outcome may be unknown; inspect the desktop and receipt before retrying"
    ))
}
fn hypr_dispatch(expression: String, deadline: Instant) -> Result<(), String> {
    let reply = command("hyprctl", &["dispatch".into(), expression], deadline)?;
    // hyprctl exits successfully for warning replies, including a missing
    // target window. Its process exit status alone is not acknowledgement.
    check_dispatch_reply(&reply)
}
fn active(deadline: Instant) -> Result<Value, String> {
    let v = hypr_json("activewindow", deadline)?;
    Ok(
        json!({"address":v.get("address"),"class":v.get("class"),"title":v.get("title").and_then(Value::as_str).map(|s|s.chars().take(200).collect::<String>())}),
    )
}
fn focus_guard(expected: &Option<String>, deadline: Instant) -> Result<(), String> {
    let current = active(deadline)?;
    if current.get("address").and_then(Value::as_str) != expected.as_deref() {
        return Err(
            "Active window changed; input stopped. Take a new status before continuing".into(),
        );
    }
    Ok(())
}
fn geometries(v: &Value) -> Result<Vec<MonitorGeometry>, String> {
    let list = v.as_array().ok_or("Monitor JSON is not an array")?;
    let mut out = Vec::new();
    for m in list {
        let output = m
            .get("name")
            .and_then(Value::as_str)
            .ok_or("Monitor name missing")?
            .to_string();
        let scale = m.get("scale").and_then(Value::as_f64).unwrap_or(1.0);
        let transform = m.get("transform").and_then(Value::as_i64).unwrap_or(0);
        let mut w = m
            .get("width")
            .and_then(Value::as_f64)
            .ok_or("Monitor width missing")?;
        let mut h = m
            .get("height")
            .and_then(Value::as_f64)
            .ok_or("Monitor height missing")?;
        if !scale.is_finite()
            || !(0.1..=8.0).contains(&scale)
            || w <= 0.0
            || h <= 0.0
            || w > 65536.0
            || h > 65536.0
        {
            return Err("Unsupported monitor geometry".into());
        }
        if transform % 2 != 0 {
            std::mem::swap(&mut w, &mut h);
        }
        out.push(MonitorGeometry {
            output,
            x: m.get("x").and_then(Value::as_f64).unwrap_or(0.0),
            y: m.get("y").and_then(Value::as_f64).unwrap_or(0.0),
            logical_width: w / scale,
            logical_height: h / scale,
            scale,
            transform,
        });
    }
    if out.is_empty() {
        return Err("No connected Hyprland monitors".into());
    }
    Ok(out)
}
fn monitors(deadline: Instant) -> Result<(Value, Vec<MonitorGeometry>), String> {
    let raw = hypr_json("monitors", deadline)?;
    let geo = geometries(&raw)?;
    Ok((raw, geo))
}
fn docs() -> Value {
    json!({"language":"typed JSON actions, not JavaScript","actions":["status","screenshot","move","click","key","type_text","scroll","wait"],"input_guard":"expected_active_window from fresh status, checked before every input and after cursor movement","coordinates":"logical global Hyprland coordinates, or screenshot pixels with returned frame_id; layout changes invalidate the frame","scroll":"dx/dy are relative wheel steps; positive dy scrolls up","keys":"US physical letters/digits, navigation/editing keys, F1–F12 and named punctuation; lettercase ignored, use SHIFT for uppercase; modifiers CTRL SHIFT ALT SUPER","replay":"Reuse request_id only to retrieve receipt; unknown outcomes never dispatch again","type_text":"1-512 printable US ASCII bytes, 8 ms hold/delay; use guarded key actions for Tab/Return. Unicode/controls/non-US/Caps Lock rejected. No clipboard/password reads; text never echoed","key_event_delay_ms":KEY_EVENT_DELAY_MS,"examples":[{"request_id":"status_1","actions":[{"action":"status"}]},{"request_id":"image_1","actions":[{"action":"screenshot"}]},{"request_id":"key_1","expected_active_window":"0xFROM_STATUS","actions":[{"action":"key","key":"l","modifiers":["CTRL"]}]}]})
}
fn status(deadline: Instant) -> Result<Value, String> {
    let (_, geometry) = monitors(deadline)?;
    Ok(
        json!({"backend":"native-hyprland","active_window":active(deadline)?,"monitors":geometry,"cursor":hypr_json("cursorpos",deadline).ok(),"ydotool_socket_present":std::env::var_os("YDOTOOL_SOCKET").map(PathBuf::from).unwrap_or_else(||PathBuf::from(format!("/run/user/{}/.ydotool_socket",std::env::var("UID").unwrap_or_else(|_|"1000".into())))).exists(),"docs":docs()}),
    )
}
fn png_size(p: &Path) -> Result<(u32, u32), String> {
    let mut f = File::open(p).map_err(err)?;
    let mut h = [0u8; 24];
    f.read_exact(&mut h).map_err(err)?;
    if &h[..8] != b"\x89PNG\r\n\x1a\n" {
        return Err("grim did not return PNG".into());
    }
    let w = u32::from_be_bytes(h[16..20].try_into().map_err(err)?);
    let h = u32::from_be_bytes(h[20..24].try_into().map_err(err)?);
    if w == 0 || h == 0 {
        return Err("Empty screenshot".into());
    }
    Ok((w, h))
}
fn screenshot(
    id: &str,
    index: usize,
    output: &Option<String>,
    state: &Path,
    deadline: Instant,
) -> Result<Value, String> {
    let (raw, geo) = monitors(deadline)?;
    let wanted = output.clone().or_else(|| {
        raw.as_array()?
            .iter()
            .find(|m| m.get("focused") == Some(&Value::Bool(true)))?
            .get("name")?
            .as_str()
            .map(str::to_owned)
    });
    let monitor = geo
        .iter()
        .find(|m| Some(&m.output) == wanted.as_ref())
        .or_else(|| if wanted.is_none() { geo.first() } else { None })
        .ok_or("Requested monitor is not connected")?
        .clone();
    let frame_id = format!("{id}_{index}");
    let pictures = crate::storage_paths::config_root(&home()).join("cua/screenshots");
    fs::create_dir_all(&pictures).map_err(err)?;
    let path = pictures.join(format!("codex-free-cua-{frame_id}.png"));
    drop(create_private(&path)?);
    command(
        "grim",
        &[
            "-o".into(),
            monitor.output.clone(),
            "-s".into(),
            "1".into(),
            path.to_string_lossy().into(),
        ],
        deadline,
    )?;
    if fs::metadata(&path).map_err(err)?.len() > MAX_IMAGE {
        return Err("Screenshot exceeds 5 MiB; choose a smaller monitor".into());
    }
    let (width, height) = png_size(&path)?;
    let capture = Capture {
        frame_id: frame_id.clone(),
        path: path.to_string_lossy().into(),
        width,
        height,
        monitor,
    };
    write_new_json(
        &state.join("captures").join(format!("{frame_id}.json")),
        &capture,
    )?;
    Ok(
        json!({"frame_id":capture.frame_id,"path":capture.path,"width":width,"height":height,"logical_monitor":capture.monitor,"pixel_to_logical":{"x_scale":capture.monitor.logical_width/f64::from(width),"y_scale":capture.monitor.logical_height/f64::from(height),"x_origin":capture.monitor.x,"y_origin":capture.monitor.y},"active_window":active(deadline)?}),
    )
}
fn point(
    x: f64,
    y: f64,
    space: Space,
    frame_id: &Option<String>,
    state: &Path,
    geo: &[MonitorGeometry],
) -> Result<(i32, i32), String> {
    if !x.is_finite() || !y.is_finite() {
        return Err("Coordinates must be finite".into());
    }
    let (x, y) = if space == Space::Screenshot {
        let id = frame_id
            .as_deref()
            .filter(|s| safe_frame_id(s))
            .ok_or("Screenshot coordinates require a valid frame_id")?;
        let c: Capture = read_json(&state.join("captures").join(format!("{id}.json")))?;
        if !geo.contains(&c.monitor) {
            return Err("Monitor geometry changed since screenshot; take a new screenshot".into());
        }
        if x < 0.0 || y < 0.0 || x >= f64::from(c.width) || y >= f64::from(c.height) {
            return Err("Point is outside the referenced screenshot".into());
        }
        (
            c.monitor.x + x * c.monitor.logical_width / f64::from(c.width),
            c.monitor.y + y * c.monitor.logical_height / f64::from(c.height),
        )
    } else {
        (x, y)
    };
    if x.abs() > 1_000_000.0
        || y.abs() > 1_000_000.0
        || !geo.iter().any(|m| {
            x >= m.x && y >= m.y && x < m.x + m.logical_width && y < m.y + m.logical_height
        })
    {
        return Err("Point is outside connected monitor geometry".into());
    }
    Ok((x.floor() as i32, y.floor() as i32))
}
fn move_to(
    x: f64,
    y: f64,
    space: Space,
    frame_id: &Option<String>,
    state: &Path,
    deadline: Instant,
) -> Result<(), String> {
    let (_, geo) = monitors(deadline)?;
    let (x, y) = point(x, y, space, frame_id, state, &geo)?;
    hypr_dispatch(format!("hl.dsp.cursor.move({{x={x},y={y}}})"), deadline)
}
fn perform(
    a: &Action,
    r: &CuaRequest,
    index: usize,
    state: &Path,
    deadline: Instant,
) -> Result<Value, String> {
    match a {
        Action::Status => status(deadline),
        Action::Screenshot { output } => screenshot(&r.request_id, index, output, state, deadline),
        Action::Wait { milliseconds } => {
            thread::sleep(Duration::from_millis(*milliseconds));
            Ok(json!({"waited_ms":milliseconds}))
        }
        Action::Move {
            x,
            y,
            space,
            frame_id,
        } => {
            focus_guard(&r.expected_active_window, deadline)?;
            move_to(*x, *y, *space, frame_id, state, deadline)?;
            Ok(json!({"action":"move","dispatched":true}))
        }
        Action::Click {
            x,
            y,
            button,
            space,
            frame_id,
        } => {
            focus_guard(&r.expected_active_window, deadline)?;
            move_to(*x, *y, *space, frame_id, state, deadline)?;
            focus_guard(&r.expected_active_window, deadline)?;
            let code = match button {
                Button::Left => "0xC0",
                Button::Right => "0xC1",
                Button::Middle => "0xC2",
            };
            command("ydotool", &["click".into(), code.into()], deadline)?;
            Ok(json!({"action":"click","dispatched":true}))
        }
        Action::Scroll {
            x,
            y,
            dx,
            dy,
            space,
            frame_id,
        } => {
            focus_guard(&r.expected_active_window, deadline)?;
            move_to(*x, *y, *space, frame_id, state, deadline)?;
            focus_guard(&r.expected_active_window, deadline)?;
            command(
                "ydotool",
                &[
                    "mousemove".into(),
                    "--wheel".into(),
                    "--".into(),
                    dx.to_string(),
                    dy.to_string(),
                ],
                deadline,
            )?;
            Ok(json!({"action":"scroll","dispatched":true}))
        }
        Action::Key { key, modifiers } => {
            let (events, release) = key_plan(key, modifiers)?;
            require_ydotool_keymap(deadline)?;
            focus_guard(&r.expected_active_window, deadline)?;
            let mut args = vec!["key".into(), format!("--key-delay={KEY_EVENT_DELAY_MS}")];
            args.extend(events);
            if let Err(error) = command("ydotool", &args, deadline) {
                return Err(input_error(error, release_only(release)));
            }
            Ok(json!({"action":"key","backend":"ydotool","dispatched":true}))
        }
        Action::TypeText { text } => {
            require_ydotool_keymap(deadline)?;
            focus_guard(&r.expected_active_window, deadline)?;
            let p = state
                .join("requests")
                .join(format!("{}_{index}.text", r.request_id));
            let mut f = create_private(&p)?;
            f.write_all(text.as_bytes()).map_err(err)?;
            drop(f);
            let result = command(
                "ydotool",
                &[
                    "type".into(),
                    format!("--key-delay={TYPE_EVENT_DELAY_MS}"),
                    format!("--key-hold={TYPE_EVENT_DELAY_MS}"),
                    "--file".into(),
                    p.to_string_lossy().into(),
                ],
                deadline,
            );
            let _ = fs::remove_file(p);
            if let Err(error) = result {
                return Err(input_error(error, release_only(text_release_events())));
            }
            Ok(json!({"action":"type_text","dispatched":true}))
        }
    }
}
#[cfg(unix)]
struct DesktopLock(File);
#[cfg(unix)]
impl Drop for DesktopLock {
    fn drop(&mut self) {
        use std::os::fd::AsRawFd;
        unsafe {
            libc::flock(self.0.as_raw_fd(), libc::LOCK_UN);
        }
    }
}
#[cfg(unix)]
fn desktop_lock(state: &Path) -> Result<DesktopLock, String> {
    use std::os::{fd::AsRawFd, unix::fs::OpenOptionsExt};
    let f = OpenOptions::new()
        .read(true)
        .write(true)
        .create(true)
        .truncate(false)
        .mode(0o600)
        .custom_flags(libc::O_NOFOLLOW)
        .open(state.join("desktop.lock"))
        .map_err(err)?;
    if unsafe { libc::flock(f.as_raw_fd(), libc::LOCK_EX | libc::LOCK_NB) } != 0 {
        return Err("Desktop action batch already running; no new input dispatched".into());
    }
    Ok(DesktopLock(f))
}
/// Execute on the native desktop. The journal is shared by JSONL and MCP callers.
pub fn execute_native(request: CuaRequest) -> Result<Value, String> {
    validate(&request)?;
    let fp = fingerprint(&request)?;
    let state = state_dir();
    for p in [
        state.clone(),
        state.join("requests"),
        state.join("receipts"),
        state.join("captures"),
    ] {
        private_dir(&p)?;
    }
    #[cfg(unix)]
    let _lock = desktop_lock(&state)?;
    let final_path = state
        .join("receipts")
        .join(format!("{}.json", request.request_id));
    if final_path.exists() {
        let old: Receipt = read_json(&final_path)?;
        if old.fingerprint != fp {
            return Err("request_id already belongs to different actions".into());
        }
        let mut v = old.response;
        v["cached"] = Value::Bool(true);
        return Ok(v);
    }
    let started = state
        .join("receipts")
        .join(format!("{}.started", request.request_id));
    if started.exists() {
        verify_started(&started, &fp)?;
        return Ok(
            json!({"request_id":request.request_id,"state":"outcome_unknown","dispatched":false,"reconcile_before_retry":true}),
        );
    }
    write_new_json(&started, &json!({"fingerprint":fp,"state":"started"}))?;
    let deadline = Instant::now() + Duration::from_secs(30);
    let mut results = Vec::new();
    let mut failure = None;
    for (index, a) in request.actions.iter().enumerate() {
        match perform(a, &request, index, &state, deadline) {
            Ok(v) => results.push(v),
            Err(e) => {
                failure = Some(e);
                break;
            }
        }
    }
    let response = json!({"request_id":request.request_id,"state":if failure.is_some(){"stopped"}else{"completed"},"results":results,"error":failure,"reconcile_before_retry":failure.is_some()});
    let partial = final_path.with_extension("partial");
    write_new_json(
        &partial,
        &Receipt {
            fingerprint: fp,
            response: response.clone(),
        },
    )?;
    fs::rename(partial, &final_path).map_err(err)?;
    sync_parent(&final_path)?;
    Ok(response)
}
pub fn execute(request: CuaRequest) -> Result<Value,String> {
    if !native_session_available() {
        return Err("Start Remote Control in the desktop session to use computer actions".into());
    }
    execute_native(request)
}
pub fn mapped_screenshot(path: &str) -> Result<PathBuf, String> {
    let native = Path::new(path);
    let prefix = Path::new("/home/a/.config/remote-control/cua/screenshots");
    // Existing receipts may still refer to old captures; read them without
    // creating or writing any legacy directory.
    let legacy = Path::new("/home/a/Pictures/Screenshots");
    if (native.parent() != Some(prefix) && !(native.parent() == Some(legacy) && native.is_file()))
        || native
            .file_name()
            .and_then(|s| s.to_str())
            .is_none_or(|s| !s.starts_with("codex-free-cua-") || !s.ends_with(".png"))
    {
        return Err("Unexpected CUA screenshot path".into());
    }
    Ok(native.to_path_buf())
}
#[cfg(test)]
fn native_failure(started: &Path, error: String) -> Value {
    if started.exists() {
        json!({"state":"outcome_unknown","error":error,"reconcile_before_retry":true})
    } else {
        json!({"state":"rejected","error":error,"dispatched":false})
    }
}
pub fn parse_request(bytes: &[u8]) -> Result<CuaRequest, String> {
    if bytes.len() > MAX_REQUEST {
        return Err("CUA request exceeds 256 KiB".into());
    }
    let request = serde_json::from_slice(bytes)
        .map_err(|_| "Expected typed JSON CUA request, not JavaScript".to_string())?;
    validate(&request)?;
    Ok(request)
}
#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn capture_mapping_accepts_config_tree_and_rejects_other_paths() {
        assert!(
            mapped_screenshot(
                "/home/a/.config/remote-control/cua/screenshots/codex-free-cua-test.png"
            )
            .is_ok()
        );
        assert!(mapped_screenshot("/home/a/codex-free-cua-test.png").is_err());
        assert!(
            mapped_screenshot("/home/a/.config/remote-control/cua/screenshots/../secret.png")
                .is_err()
        );
        assert!(
            mapped_screenshot("/home/a/.config/remote-control/cua/screenshots/other.png").is_err()
        );
    }
    #[test]
    fn hypr_dispatch_accepts_only_exact_ok() {
        assert!(check_dispatch_reply(b"ok").is_ok());
        assert!(check_dispatch_reply(b" \tok\r\n").is_ok());
        assert!(check_dispatch_reply(b"").is_err());
        assert!(check_dispatch_reply(b"ok\nwarning: target unavailable").is_err());
    }
    #[test]
    fn hypr_dispatch_warning_preserves_uncertainty() {
        let warning = b"warning: send_shortcut: window not found\n";
        let error = check_dispatch_reply(warning).unwrap_err();
        assert!(error.contains("window not found"));
        assert!(error.contains("input outcome may be unknown"));
        assert!(error.contains("before retrying"));
        let long_reply = format!("warning: {}", "x".repeat(2000));
        assert!(
            check_dispatch_reply(long_reply.as_bytes())
                .unwrap_err()
                .len()
                < 600
        );
    }
    #[test]
    fn rejects_unguarded_input_and_lua_injection() {
        assert!(
            parse_request(br#"{"request_id":"x","actions":[{"action":"key","key":"l"}]}"#).is_err()
        );
        assert!(parse_request(br#"{"request_id":"x","expected_active_window":"0xabc","actions":[{"action":"key","key":"l');hl.dsp.exit()"}]}"#).is_err());
    }
    #[test]
    fn mapping_honors_fractional_scale_rotation_and_negative_origin() {
        let v = json!([{"name":"left","x":-1200,"y":0,"width":1800,"height":3200,"scale":1.5,"transform":1}]);
        let g = geometries(&v).unwrap();
        assert!((g[0].logical_width - 3200.0 / 1.5).abs() < 0.001);
        assert!((g[0].logical_height - 1200.0).abs() < 0.001);
        assert_eq!(
            point(-1000.0, 10.0, Space::Logical, &None, Path::new("."), &g).unwrap(),
            (-1000, 10)
        );
        assert!(point(5000.0, 10.0, Space::Logical, &None, Path::new("."), &g).is_err());
    }
    #[test]
    fn screenshot_mapping_rejects_changed_monitor() {
        let d = tempfile::tempdir().unwrap();
        fs::create_dir(d.path().join("captures")).unwrap();
        let m = MonitorGeometry {
            output: "DP-1".into(),
            x: -100.0,
            y: 50.0,
            logical_width: 200.0,
            logical_height: 100.0,
            scale: 2.0,
            transform: 0,
        };
        let c = Capture {
            frame_id: "f".into(),
            path: "unused".into(),
            width: 400,
            height: 200,
            monitor: m.clone(),
        };
        write_new_json(&d.path().join("captures/f.json"), &c).unwrap();
        assert_eq!(
            point(
                200.0,
                100.0,
                Space::Screenshot,
                &Some("f".into()),
                d.path(),
                std::slice::from_ref(&m)
            )
            .unwrap(),
            (0, 100)
        );
        let mut changed = m;
        changed.scale = 1.5;
        assert!(
            point(
                200.0,
                100.0,
                Space::Screenshot,
                &Some("f".into()),
                d.path(),
                &[changed]
            )
            .is_err()
        );
    }
    #[test]
    fn request_ids_cannot_escape_private_storage() {
        assert!(!safe_id("../other"));
        assert!(!safe_id("x.service/a"));
        assert!(safe_id("probe_1-abc"));
    }
    #[test]
    fn minimum_scroll_integer_rejects_without_panicking() {
        assert!(parse_request(br#"{"request_id":"scroll","expected_active_window":"0xabc","actions":[{"action":"scroll","x":1,"y":1,"dy":-2147483648}]}"#).is_err());
    }
    #[test]
    fn crash_marker_keeps_action_identity() {
        let d = tempfile::tempdir().unwrap();
        let p = d.path().join("started");
        write_new_json(&p, &json!({"fingerprint":"original"})).unwrap();
        assert!(verify_started(&p, "original").is_ok());
        assert!(verify_started(&p, "different").is_err());
    }
    #[cfg(unix)]
    #[test]
    fn private_paths_reject_symlinks_without_chmodding_target() {
        use std::os::unix::fs::{PermissionsExt, symlink};
        let d = tempfile::tempdir().unwrap();
        let target = d.path().join("target");
        fs::create_dir(&target).unwrap();
        fs::set_permissions(&target, fs::Permissions::from_mode(0o755)).unwrap();
        let alias = d.path().join("alias");
        symlink(&target, &alias).unwrap();
        assert!(private_dir(&alias).is_err());
        assert!(private_dir(&alias.join("nested")).is_err());
        assert_eq!(
            fs::metadata(&target).unwrap().permissions().mode() & 0o777,
            0o755
        );
    }
    #[cfg(unix)]
    #[test]
    fn desktop_lock_serializes_independent_native_callers() {
        let d = tempfile::tempdir().unwrap();
        let first = desktop_lock(d.path()).unwrap();
        assert!(desktop_lock(d.path()).is_err());
        drop(first);
        assert!(desktop_lock(d.path()).is_ok());
    }
    #[test]
    fn native_error_after_intent_never_claims_no_dispatch() {
        let d = tempfile::tempdir().unwrap();
        let marker = d.path().join("started");
        let before = native_failure(&marker, "before".into());
        assert_eq!(before["dispatched"], false);
        write_new_json(&marker, &json!({"fingerprint":"original"})).unwrap();
        let after = native_failure(&marker, "receipt unavailable".into());
        assert_eq!(after["state"], "outcome_unknown");
        assert!(after.get("dispatched").is_none());
        assert_eq!(after["reconcile_before_retry"], true);
    }
    #[test]
    fn raw_key_plan_balances_chords_and_reverse_release() {
        let (events, release) = key_plan("n", &["CTRL".into()]).unwrap();
        assert_eq!(events, ["29:1", "49:1", "49:0", "29:0"]);
        assert_eq!(release, ["49:0", "29:0"]);
        let (events, release) = key_plan("Return", &["CTRL".into(), "SHIFT".into()]).unwrap();
        assert_eq!(events, ["29:1", "42:1", "28:1", "28:0", "42:0", "29:0"]);
        assert_eq!(release, ["28:0", "42:0", "29:0"]);
        assert!(key_plan("n", &["CTRL".into(), "CTRL".into()]).is_err());
        assert!(KEY_EVENT_DELAY_MS > 0);
    }
    #[test]
    fn raw_named_keys_are_bounded_and_not_shell_or_lua() {
        assert_eq!(raw_keycode("L"), Some(38));
        assert_eq!(raw_keycode("Page_Up"), Some(104));
        assert_eq!(raw_keycode("F12"), Some(88));
        assert_eq!(raw_keycode("slash"), Some(53));
        assert!(raw_keycode("F13").is_none());
        assert!(key_plan("l');hl.dsp.exit()", &[]).is_err());
    }
    #[test]
    fn paced_text_rejects_unicode_controls_and_overlong_requests() {
        assert!(validate_text("Hello []{}:\\!?").is_ok());
        for text in [
            "",
            "caf\u{00e9}",
            "\t",
            "\n",
            "\r",
            "\u{0000}",
            "\u{001b}",
            "\u{007f}",
        ] {
            assert!(validate_text(text).is_err());
        }
        assert!(validate_text(&"a".repeat(MAX_TEXT_BYTES)).is_ok());
        assert!(validate_text(&"a".repeat(MAX_TEXT_BYTES + 1)).is_err());
        assert!((MAX_TEXT_BYTES as u64) * TYPE_EVENT_DELAY_MS * 2 < 10000);
    }
    #[test]
    fn raw_keyboard_requires_identified_unmodified_us_devices() {
        let first = json!({"name":"ydotoold-virtual-device","layout":"us","active_keymap":"English (US)","variant":"","options":"","capsLock":false});
        let mut second = first.clone();
        second["name"] = json!("ydotoold-virtual-device-2");
        let known =
            json!({"keyboards":[first.clone(),second.clone(),{"name":"physical","layout":"de"}]});
        assert_eq!(check_ydotool_keymap(&known).unwrap(), 2);
        for (field, value) in [
            ("layout", json!("de")),
            ("active_keymap", json!("German")),
            ("variant", json!("dvorak")),
            ("options", json!("ctrl:swapcaps")),
            ("capsLock", json!(true)),
        ] {
            let mut changed = second.clone();
            changed[field] = value;
            assert!(check_ydotool_keymap(&json!({"keyboards":[first.clone(),changed]})).is_err());
        }
        assert!(check_ydotool_keymap(&json!({"keyboards":[]})).is_err());
        assert!(
            check_ydotool_keymap(&json!({"keyboards":[{"name":"ydotoold-virtual-device"}]}))
                .is_err()
        );
    }
    #[test]
    fn cleanup_contains_only_key_releases_and_preserves_uncertainty() {
        let releases = text_release_events();
        assert!(releases.iter().all(|event| event.ends_with(":0")));
        assert!(releases.contains(&"42:0".into()));
        assert!(!releases.contains(&"15:0".into()));
        assert!(!releases.contains(&"28:0".into()));
        assert!(input_error("timeout".into(), true).contains("outcome remains unknown"));
        assert!(input_error("timeout".into(), false).contains("could not be confirmed"));
    }
}
