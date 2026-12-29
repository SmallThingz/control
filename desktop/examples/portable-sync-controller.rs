//! Owned synthetic integration fixture; invokes the exact production retained
//! session and shared library, not a new public Control command.
#[path = "../src/browser_portable_sync.rs"]
mod browser_portable_sync;
#[path = "../src/mysync_abi.rs"]
mod mysync_abi;
#[path = "../src/portable_direct.rs"]
mod portable_direct;
use std::io::{self, BufRead, Write};
fn main() {
    let mut session = browser_portable_sync::Session::new(std::sync::Arc::new(
        browser_portable_sync::Cancellation::default(),
    ));
    let stdin = io::stdin();
    let mut stdout = io::stdout();
    for line in stdin.lock().lines() {
        let line = line.unwrap();
        assert!(line.len() <= 1_000_000);
        let value: serde_json::Value = serde_json::from_str(&line).unwrap();
        let response = match session.command(value) {
            Ok(value) => serde_json::json!({"value":value}),
            Err(error) => serde_json::json!({"error":error}),
        };
        writeln!(&mut stdout, "{response}").unwrap();
        stdout.flush().unwrap();
    }
}
