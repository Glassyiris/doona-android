//! The engine as the app opens it on first run, driven through the in-process API. Each test runs
//! its steps in child processes (`common::run`): honk allows one engine per process.

mod common;

use common::{REVISIONS, TempDir, call, ok, open, step};
use doonacore::engine;
use honk_core::embed::ThreadHooks;
use serde_json::{Value, json};
use std::sync::Arc;

/// Before `open`, the API answers 503 with honk's error envelope, and the state is `unopened`.
#[test]
fn the_api_answers_503_before_open() {
    let Some(_) = step() else {
        let dir = TempDir::new("before-open");
        return common::run("the_api_answers_503_before_open", "call", dir.path());
    };
    let (status, body) = call("GET", "/api/v1/runtime", None, &[]);
    assert_eq!(status, 503, "{body}");
    assert_eq!(body["error"]["code"], "temporarily_unavailable", "{body}");
    assert_eq!(engine::state(), "unopened");
}

/// The first open imports the app's first-run config as revision 1, the runtime answers, and a
/// settings write takes. A second open answers none and keeps the engine.
#[test]
fn the_first_open_imports_revision_one_and_takes_a_settings_write() {
    let Some(_) = step() else {
        let dir = TempDir::new("first-run");
        common::first_run(dir.path());
        let test = "the_first_open_imports_revision_one_and_takes_a_settings_write";
        return common::run(test, "open", dir.path());
    };
    let dir = common::dir();
    open(&dir);
    assert_eq!(engine::state(), "standby");
    ok("GET", "/api/v1/runtime", None);
    let revisions = ok("GET", REVISIONS, None);
    assert_eq!(revisions["active"], 1, "{revisions}");
    let numbers: Vec<&Value> = revisions["revisions"]
        .as_array()
        .unwrap()
        .iter()
        .map(|r| &r["revision"])
        .collect();
    assert_eq!(numbers, [&json!(1)], "{revisions}");
    let off = json!({ "subscriptions": { "auto_update": false } });
    ok("PATCH", "/api/v1/runtime/settings", Some(off));
    let settings = ok("GET", "/api/v1/runtime/settings", None);
    assert_eq!(
        settings["subscriptions"]["auto_update"], false,
        "{settings}"
    );
    assert_eq!(common::open_with(&dir, ThreadHooks::default()), None);
    assert_eq!(engine::state(), "standby");
}

/// A config write honk refuses leaves the active revision and its text as they were.
#[test]
fn an_invalid_write_leaves_the_active_revision() {
    let Some(_) = step() else {
        let dir = TempDir::new("invalid-write");
        common::first_run(dir.path());
        let test = "an_invalid_write_leaves_the_active_revision";
        return common::run(test, "write", dir.path());
    };
    open(&common::dir());
    let before = common::source();
    let (status, answer) = common::write_source("routing { fallback: }\n");
    let refused = status != 202 || answer["status"] != "succeeded";
    assert!(refused, "{status} {answer}");
    assert_eq!(ok("GET", REVISIONS, None)["active"], 1);
    assert_eq!(common::source(), before);
}

/// A panic on one of honk's threads writes a crash file in the directory `open` named, which
/// names the thread and none of the payload.
#[test]
fn a_panic_on_an_engine_thread_writes_a_crash_file() {
    let Some(_) = step() else {
        let dir = TempDir::new("engine-panic");
        common::first_run(dir.path());
        let test = "a_panic_on_an_engine_thread_writes_a_crash_file";
        return common::run(test, "panic", dir.path());
    };
    let dir = common::dir();
    // Caught where it is raised, so the thread keeps running; the hook has written the file by then.
    let hooks = ThreadHooks {
        on_start: Some(Arc::new(|| {
            let _ = std::panic::catch_unwind(|| panic!("secret-payload"));
        })),
        on_stop: None,
    };
    assert_eq!(common::open_with(&dir, hooks), None);
    let files: Vec<_> = std::fs::read_dir(common::crash(&dir))
        .unwrap()
        .map(|e| e.unwrap().file_name().into_string().unwrap())
        .filter(|n| n.ends_with(".txt"))
        .collect();
    assert_eq!(files.len(), 1, "one file per location: {files:?}");
    let text = std::fs::read_to_string(common::crash(&dir).join(&files[0])).unwrap();
    assert!(text.starts_with("source: core\n"), "{text}");
    assert!(text.contains("\nthread: honk-embed\n"), "{text}");
    assert!(text.contains("\nmessage: panic in "), "{text}");
    assert!(!text.contains("secret-payload"), "{text}");
}
