//! Owned synthetic integration fixture; invokes the exact production retained
//! session and fixed installed helper path, not a new public Control command.
#[path = "../src/browser_portable_sync.rs"]
mod browser_portable_sync;
use std::io::{self, BufRead, Write};
#[tokio::main(flavor = "current_thread")]
async fn main() {
    let mut session = browser_portable_sync::Session::default();
    let stdin = io::stdin();
    let mut stdout = io::stdout();
    for line in stdin.lock().lines() {
        let line = line.unwrap();
        assert!(line.len() <= 1_000_000);
        let value: serde_json::Value = serde_json::from_str(&line).unwrap();
        let response = match session.command(value).await {
            Ok(value) => serde_json::json!({"value":value}),
            Err(error) => serde_json::json!({"error":error}),
        };
        writeln!(&mut stdout, "{response}").unwrap();
        stdout.flush().unwrap();
    }
}
