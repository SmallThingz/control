//! Owned fixture driver for the actual pure portable sync planner.
use std::io::{self, Read};
fn main() {
    let mut raw = String::new();
    io::stdin().read_to_string(&mut raw).unwrap();
    let output = control_core::portable_sync::plan(serde_json::from_str(&raw).unwrap());
    match output {
        Ok(value) => println!("{value}"),
        Err(error) => {
            eprintln!("{error}");
            std::process::exit(1);
        }
    }
}
