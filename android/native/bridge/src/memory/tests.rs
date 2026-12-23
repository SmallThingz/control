//! Synthetic fixtures ported from codex-free's memory_suite.rs; see LICENSE.

use super::*;
use std::fs;

const NOW: &str = "2026-01-01T00:00:00.000Z";

/// Each test owns a newly-created directory and never opens Android's live memory.
struct TempDir(PathBuf);

impl TempDir {
    fn new() -> Self {
        static NEXT: AtomicU64 = AtomicU64::new(0);
        loop {
            let path = std::env::temp_dir().join(format!(
                "control-memory-test-{}-{}",
                std::process::id(),
                NEXT.fetch_add(1, Ordering::Relaxed)
            ));
            match fs::create_dir(&path) {
                Ok(()) => return Self(path),
                Err(e) if e.kind() == std::io::ErrorKind::AlreadyExists => continue,
                Err(e) => panic!("create memory fixture: {e}"),
            }
        }
    }

    fn path(&self) -> &Path {
        &self.0
    }
}

impl Drop for TempDir {
    fn drop(&mut self) {
        let _ = fs::remove_dir_all(&self.0);
    }
}

#[test]
fn load_returns_empty_when_nothing_written() {
    let root = TempDir::new();
    let directory = root.path().join("state");
    let memory = load_memory(&directory, false).unwrap();
    assert!(memory.plan.is_none());
    assert!(memory.notes.is_empty());
}

#[test]
fn corrupt_memory_is_reported_and_preserved_on_save_and_remove() {
    let root = TempDir::new();
    let directory = root.path();
    let path = memory_path(directory);
    for raw in [b"{ not json".as_slice(), b"[]", b"\xff", br#"{"notes":[]}"#] {
        fs::write(&path, raw).unwrap();
        for args in [
            json!({}),
            json!({"key":"k","value":"v"}),
            json!({"key":"k","value":""}),
        ] {
            let error = call(directory, &args).unwrap_err();
            assert!(
                error.contains("Saved memory") || error.contains("Could not read"),
                "{error}"
            );
            assert_eq!(fs::read(&path).unwrap(), raw);
        }
    }
}

#[test]
fn nonregular_memory_is_reported_and_preserved() {
    let root = TempDir::new();
    let directory = root.path();
    let path = memory_path(directory);
    fs::create_dir(&path).unwrap();
    let sentinel = path.join("sentinel");
    fs::write(&sentinel, b"kept").unwrap();
    for args in [json!({}), json!({"key":"k","value":"v"})] {
        assert!(call(directory, &args).unwrap_err().contains("regular file"));
        assert_eq!(fs::read(&sentinel).unwrap(), b"kept");
    }

    fs::remove_file(sentinel).unwrap();
    fs::remove_dir(&path).unwrap();
    let missing = directory.join("missing-target");
    std::os::unix::fs::symlink(&missing, &path).unwrap();
    for args in [json!({}), json!({"key":"k","value":"v"})] {
        assert!(
            call(directory, &args)
                .unwrap_err()
                .contains("Could not read")
        );
        assert_eq!(fs::read_link(&path).unwrap(), missing);
    }
}

#[test]
fn load_drops_malformed_note_entries_but_keeps_good_ones() {
    // Matches the TS "drops malformed note entries but keeps the good ones":
    // load_memory parses leniently per field, so a note whose `value` is not a
    // string is skipped while the valid notes survive.
    let root = TempDir::new();
    let directory = root.path().join("state");
    remember(&directory, "good", "kept", NOW);
    let raw = std::fs::read_to_string(memory_path(&directory)).unwrap();
    let mut value: serde_json::Value = serde_json::from_str(&raw).unwrap();
    value["notes"]["bad"] = json!({ "value": 42 });
    std::fs::write(memory_path(&directory), value.to_string()).unwrap();
    let loaded = load_memory(&directory, false).unwrap();
    assert_eq!(
        loaded.notes.get("good").map(|n| n.value.as_str()),
        Some("kept")
    );
    assert!(!loaded.notes.contains_key("bad"));
    let raw = fs::read(memory_path(&directory)).unwrap();
    let error = call(&directory, &json!({"key":"new","value":"v"})).unwrap_err();
    assert!(error.contains("invalid format"));
    assert_eq!(fs::read(memory_path(&directory)).unwrap(), raw);
}

#[test]
fn remember_stores_note_and_reports_budget() {
    let root = TempDir::new();
    let directory = root.path().join("state");
    let result = remember(
        &directory,
        "why-bun",
        "Because the runtime ships a test runner.",
        NOW,
    );
    assert!(result.ok);
    assert!(result.message.contains("why-bun"));
    let note = load_memory(&directory, false)
        .unwrap()
        .notes
        .get("why-bun")
        .cloned()
        .unwrap();
    assert_eq!(note.value, "Because the runtime ships a test runner.");
    assert_eq!(note.updated_at, NOW);
}

#[test]
fn remember_survives_reload() {
    let root = TempDir::new();
    let directory = root.path().join("state");
    remember(&directory, "k", "first", NOW);
    assert!(memory_path(&directory).exists());
    let reloaded = root.path().join("state");
    assert_eq!(
        load_memory(&reloaded, false)
            .unwrap()
            .notes
            .get("k")
            .unwrap()
            .value,
        "first"
    );
}

#[test]
fn remember_replaces_existing_key() {
    let root = TempDir::new();
    let directory = root.path().join("state");
    remember(&directory, "k", "first", NOW);
    remember(&directory, "k", "second", "2026-02-02T00:00:00.000Z");
    let notes = load_memory(&directory, false).unwrap().notes;
    let keys: Vec<&String> = notes.keys().collect();
    assert_eq!(keys, vec!["k"]);
    let note = notes.get("k").unwrap();
    assert_eq!(note.value, "second");
    assert_eq!(note.updated_at, "2026-02-02T00:00:00.000Z");
}

#[test]
fn remember_empty_value_removes_key() {
    let root = TempDir::new();
    let directory = root.path().join("state");
    remember(&directory, "k", "v", NOW);
    let result = remember(&directory, "k", "   ", NOW);
    assert!(result.ok);
    assert!(result.message.contains("Removed"));
    assert!(load_memory(&directory, false).unwrap().notes.is_empty());
}

#[test]
fn remember_removing_absent_key_is_error() {
    let root = TempDir::new();
    let directory = root.path().join("state");
    let result = remember(&directory, "ghost", "", NOW);
    assert!(!result.ok);
    assert!(result.message.contains("ghost"));
}

#[test]
fn remember_trims_keys() {
    let root = TempDir::new();
    let directory = root.path().join("state");
    remember(&directory, "  spaced  ", "v", NOW);
    let notes = load_memory(&directory, false).unwrap().notes;
    let keys: Vec<&String> = notes.keys().collect();
    assert_eq!(keys, vec!["spaced"]);
}

#[test]
fn notes_bytes_counts_keys_and_values() {
    let mut notes: BTreeMap<String, MemoryNote> = BTreeMap::new();
    notes.insert(
        "ab".to_string(),
        MemoryNote {
            value: "cde".to_string(),
            updated_at: NOW.to_string(),
        },
    );
    assert_eq!(notes_bytes(&notes), 5);
}

#[test]
fn held_lock_rejects_competing_write_without_changing_saved_memory() {
    let root = TempDir::new();
    let directory = root.path();
    let path = memory_path(directory);
    call(directory, &json!({"key":"seed","value":"1"})).unwrap();
    let before = fs::read(&path).unwrap();

    let lock = MemoryLock::acquire(directory).unwrap();
    std::thread::scope(|scope| {
        let writer = scope.spawn(|| call(directory, &json!({"key":"raced","value":"2"})));
        assert_eq!(
            writer.join().unwrap().unwrap_err(),
            "Memory is busy. Retry the note change."
        );
    });
    assert_eq!(fs::read(&path).unwrap(), before);

    drop(lock);
    call(directory, &json!({"key":"raced","value":"2"})).unwrap();
    let memory = load_memory(directory, false).unwrap();
    assert_eq!(memory.notes.get("seed").unwrap().value, "1");
    assert_eq!(memory.notes.get("raced").unwrap().value, "2");
}

#[test]
fn render_returns_none_when_nothing_to_hand_over() {
    let root = TempDir::new();
    let directory = root.path().join("state");
    assert!(render_memory(&load_memory(&directory, false).unwrap()).is_none());
}

#[test]
fn render_notes_sorted_by_key() {
    let root = TempDir::new();
    let directory = root.path().join("state");
    remember(&directory, "zeta", "last", NOW);
    remember(&directory, "alpha", "first", NOW);
    let rendered = render_memory(&load_memory(&directory, false).unwrap()).unwrap();
    let alpha = rendered.find("alpha").unwrap();
    let zeta = rendered.find("zeta").unwrap();
    assert!(alpha < zeta);
    assert!(rendered.contains("- alpha: first"));
}

#[test]
fn combined_schema_and_fresh_recall_match_reference() {
    let root = TempDir::new();
    let directory = root.path().join("state");
    assert_eq!(
        call(&directory, &json!({})),
        Ok(NOTHING_REMEMBERED.to_owned())
    );
    assert!(!directory.exists());
    assert_eq!(schema()["required"], json!([]));
    assert_eq!(schema()["additionalProperties"], false);
    assert_eq!(schema()["properties"]["key"]["type"], "string");
    assert_eq!(schema()["properties"]["value"]["type"], "string");
}

#[test]
fn combined_requires_a_pair_of_strings_and_a_nonblank_key() {
    let root = TempDir::new();
    for args in [
        json!({"key":"item"}),
        json!({"value":"text"}),
        json!({"key":null,"value":"text"}),
        json!({"key":"item","value":42}),
    ] {
        assert_eq!(
            call(root.path(), &args).unwrap_err(),
            "Both key and value must be strings when saving a note"
        );
    }
    assert_eq!(
        call(root.path(), &json!({"key":"  ","value":"x"})).unwrap_err(),
        "key must be a non-empty string"
    );
    assert_eq!(
        call(root.path(), &json!({"key":"missing","value":"  "})).unwrap_err(),
        "No note named \"missing\" to remove."
    );
    assert!(!memory_path(root.path()).exists());
}

#[test]
fn exact_utf8_budget_and_overflow_never_evict_stored_notes() {
    let root = TempDir::new();
    let exactly = "é".repeat((DEFAULT_MEMORY_MAX_BYTES - 2) / 2);
    let result = call(root.path(), &json!({"key":"μ","value":exactly})).unwrap();
    assert_eq!(result, "Remembered \"μ\" (16384/16384 bytes used).");
    let before = fs::read(memory_path(root.path())).unwrap();
    assert_eq!(
        call(
            root.path(),
            &json!({"key":"μ","value":format!("{exactly}x")})
        )
        .unwrap_err(),
        "Note rejected: notes would total 16385 bytes, over the 16384-byte budget. Remove or shorten one first by calling remember with an empty value. Current keys: μ."
    );
    assert_eq!(fs::read(memory_path(root.path())).unwrap(), before);
}

#[test]
fn recall_preserves_existing_plan_sorted_notes_whitespace_and_rfc3339_timestamp() {
    let root = TempDir::new();
    let directory = root.path();
    let plan = json!({"explanation":"Migration","plan":[
        {"step":"one","status":"completed"},{"step":"two","status":"in_progress"},{"step":"three","status":"pending"}
    ]});
    fs::write(
        memory_path(directory),
        json!({"workDir":"/fixture/project","plan":plan,
        "notes":{"zeta":{"value":"last","updated_at":"fixed"}}})
        .to_string(),
    )
    .unwrap();
    call(directory, &json!({"key":" alpha ","value":"  note  "})).unwrap();
    assert_eq!(
        call(directory, &json!({})).unwrap(),
        "Plan in progress:\nMigration\n[x] one\n[~] two\n[ ] three\n1/3 steps completed\n\nNotes:\n- alpha:   note  \n- zeta: last"
    );
    let disk = fs::read_to_string(memory_path(directory)).unwrap();
    assert!(disk.ends_with('\n') && disk.starts_with("{\n"));
    let saved: Value = serde_json::from_str(&disk).unwrap();
    assert_eq!(saved["workDir"], "/fixture/project");
    assert_eq!(saved["plan"], plan);
    assert!(
        chrono::DateTime::parse_from_rfc3339(
            saved["notes"]["alpha"]["updated_at"].as_str().unwrap()
        )
        .is_ok()
    );
    call(directory, &json!({"key":"alpha","value":"\n "})).unwrap();
    assert!(
        !load_memory(directory, false)
            .unwrap()
            .notes
            .contains_key("alpha")
    );
    assert_eq!(fs::read_dir(directory).unwrap().count(), 1);
}

#[test]
fn concurrent_writers_keep_distinct_notes_and_remove_temporary_files() {
    let root = TempDir::new();
    let directory = root.path();
    let results = std::thread::scope(|scope| {
        let writers: Vec<_> = (0..8)
            .map(|i| {
                scope.spawn(move || {
                    let key = format!("k{i}");
                    let started = Instant::now();
                    let result = remember(directory, &key, "v", NOW);
                    (key, result, started.elapsed())
                })
            })
            .collect();
        writers
            .into_iter()
            .map(|writer| writer.join().expect("memory fixture writer panicked"))
            .collect::<Vec<_>>()
    });
    eprintln!("Concurrent memory fixture outcomes: {results:?}");
    assert!(
        results.iter().all(|(_, result, _)| {
            result.ok || result.message == "Memory is busy. Retry the note change."
        }),
        "Unexpected memory write failure: {results:?}"
    );

    let memory = load_memory(directory, false)
        .unwrap_or_else(|error| panic!("After concurrent writes: {error}; outcomes: {results:?}"));
    assert_eq!(
        memory.notes.len(),
        results.iter().filter(|(_, result, _)| result.ok).count(),
        "Saved notes must match successful writes: {results:?}"
    );
    for (key, result, _) in &results {
        if result.ok {
            let note = memory.notes.get(key).expect("successful note missing");
            assert_eq!(note.value, "v");
            assert_eq!(note.updated_at, NOW);
        } else {
            assert!(
                !memory.notes.contains_key(key),
                "A busy result must precede any write: {results:?}"
            );
        }
    }

    // The bounded lock permits a definitive pre-write busy result. After all
    // competitors have joined, retry only those keys once; never retry I/O errors.
    for (key, result, _) in &results {
        if !result.ok {
            let started = Instant::now();
            let retry = remember(directory, key, "v", NOW);
            eprintln!(
                "Memory fixture serial retry {key}: {retry:?}; {:?}",
                started.elapsed()
            );
            assert!(
                retry.ok,
                "Single busy-key retry failed: {retry:?}; initial: {results:?}"
            );
        }
    }
    let memory = load_memory(directory, false).unwrap();
    assert_eq!(memory.notes.len(), 8);
    for (key, _, _) in &results {
        let note = memory.notes.get(key).expect("final note missing");
        assert_eq!(note.value, "v");
        assert_eq!(note.updated_at, NOW);
    }
    assert_eq!(fs::read_dir(directory).unwrap().count(), 1);
}

#[test]
fn write_failure_returns_an_error_and_preserves_the_destination() {
    let root = TempDir::new();
    let path = root.path().join("regular-file");
    fs::write(&path, "fixture").unwrap();
    let error = call(&path, &json!({"key":"k","value":"v"})).unwrap_err();
    assert!(
        error.starts_with("Could not lock memory storage at "),
        "{error}"
    );
    assert_eq!(fs::read_to_string(&path).unwrap(), "fixture");
}

#[test]
fn failed_delete_leaves_the_note_saved_and_reports_an_error() {
    let root = TempDir::new();
    let directory = root.path();
    call(directory, &json!({"key":"keep","value":"original"})).unwrap();
    let path = memory_path(directory);
    let original = fs::read(&path).unwrap();
    let unavailable = directory.join("regular-file");
    fs::write(&unavailable, b"fixture").unwrap();

    let result = remember_locked(directory, "keep", "", NOW, |_, candidate| {
        assert!(!candidate.notes.contains_key("keep"));
        save_memory(&unavailable, candidate)
    });
    assert!(!result.ok);
    assert!(result.message.contains("was not removed"));
    assert_eq!(fs::read(&path).unwrap(), original);
    assert!(
        call(directory, &json!({}))
            .unwrap()
            .contains("keep: original")
    );

    call(directory, &json!({"key":"keep","value":""})).unwrap();
    assert_eq!(call(directory, &json!({})).unwrap(), NOTHING_REMEMBERED);
}

#[test]
fn legacy_lock_marker_does_not_block_saves_and_private_scopes_remain_independent() {
    use std::os::unix::fs::PermissionsExt;
    let root = TempDir::new();
    let first = root.path().join("first");
    let second = root.path().join("second");
    fs::create_dir(&first).unwrap();
    let legacy_lock = first.join("memory.json.lock");
    fs::write(&legacy_lock, b"old writer marker").unwrap();
    assert!(remember(&first, "here", "only", NOW).ok);
    assert_eq!(fs::read(&legacy_lock).unwrap(), b"old writer marker");
    assert_eq!(
        fs::metadata(memory_path(&first))
            .unwrap()
            .permissions()
            .mode()
            & 0o077,
        0
    );
    assert_eq!(call(&second, &json!({})).unwrap(), NOTHING_REMEMBERED);
    assert!(!second.exists());
}
