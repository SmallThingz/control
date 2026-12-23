#[cfg(any(target_os = "android", target_os = "linux"))]
use phone_bridge::files;
#[cfg(any(target_os = "android", target_os = "linux"))]
use std::io::{self, Read, Write};

#[cfg(any(target_os = "android", target_os = "linux"))]
fn main() -> Result<(), Box<dyn std::error::Error>> {
    // JSON escapes can require six bytes per input byte. Never accept an unbounded pipe.
    const MAX_INPUT: u64 = 256 * 1024;
    let mut input = Vec::new();
    io::stdin().take(MAX_INPUT + 1).read_to_end(&mut input)?;
    if input.len() as u64 > MAX_INPUT {
        return Err("file request too large".into());
    }
    let request = serde_json::from_slice(&input).map_err(|_| "invalid file request")?;
    let result = files::execute(request).ok_or("file request rejected")?;
    let mut stdout = io::stdout().lock();
    serde_json::to_writer(&mut stdout, &result)?;
    stdout.write_all(b"\n")?;
    Ok(())
}

#[cfg(not(any(target_os = "android", target_os = "linux")))]
fn main() {
    eprintln!("The file helper requires Android or Linux.");
    std::process::exit(1);
}
