//! Return freed glibc heap pages to the OS in a long-lived, bursty tool server.
//! This changes allocator retention, not live allocations or running jobs.
#[cfg(all(target_os = "linux", target_env = "gnu"))]
pub fn configure() {
    // Set before Tokio starts worker threads. Keep large transient buffers mmap-backed
    // rather than allowing glibc's adaptive threshold to strand them in thread arenas.
    unsafe {
        libc::mallopt(libc::M_MMAP_THRESHOLD, 128 * 1024);
        libc::mallopt(libc::M_TRIM_THRESHOLD, 128 * 1024);
    }
}
#[cfg(not(all(target_os = "linux", target_env = "gnu")))]
pub fn configure() {}

pub fn release_unused() {
    #[cfg(all(target_os = "linux", target_env = "gnu"))]
    // malloc_trim touches allocator metadata only; live Rust allocations are retained.
    unsafe {
        libc::malloc_trim(0);
    }
}

pub fn status() -> serde_json::Value {
    let mut fields = serde_json::Map::new();
    fields.insert("pid".into(), serde_json::json!(std::process::id()));
    if let Ok(status) = std::fs::read_to_string("/proc/self/status") {
        for (source, target) in [
            ("VmRSS:", "rss_kib"),
            ("VmSwap:", "swap_kib"),
            ("VmHWM:", "peak_rss_kib"),
        ] {
            if let Some(value) = status
                .lines()
                .find_map(|line| line.strip_prefix(source))
                .and_then(|v| v.split_whitespace().next())
                .and_then(|v| v.parse::<u64>().ok())
            {
                fields.insert(target.into(), serde_json::json!(value));
            }
        }
    }
    #[cfg(all(target_os = "linux", target_env = "gnu"))]
    {
        // glibc snapshots its own accounting; no heap traversal or user data is exposed.
        let info = unsafe { libc::mallinfo2() };
        fields.insert(
            "allocator_live_bytes".into(),
            serde_json::json!(info.uordblks + info.hblkhd),
        );
        fields.insert(
            "allocator_free_arena_bytes".into(),
            serde_json::json!(info.fordblks),
        );
    }
    serde_json::Value::Object(fields)
}

pub fn start_reclaimer() {
    tokio::spawn(async {
        let mut interval = tokio::time::interval(std::time::Duration::from_secs(30));
        interval.set_missed_tick_behavior(tokio::time::MissedTickBehavior::Delay);
        loop {
            interval.tick().await;
            let _ = tokio::task::spawn_blocking(release_unused).await;
        }
    });
}
