//! Opening on a state database whose active revision was corrupted offline: with an earlier good
//! revision honk opens in recovery and restores it on request; with none, `open` fails with its
//! error JSON. Each step runs in a child process (`common::run`).

mod common;

use common::{Allow, REVISIONS, TempDir, call, ok, open, step};
use doonacore::engine;
use serde_json::{Value, json};
use std::os::fd::AsFd;
use std::os::unix::net::UnixDatagram;
use std::path::Path;
use std::sync::Arc;

/// Breaks the active revision's sources in the state database, as a damaged file would.
fn corrupt_active(dir: &Path) {
    let db = rusqlite::Connection::open(common::data(dir).join("state/honk.db")).unwrap();
    let changed = db
        .execute(
            "UPDATE revision SET sources='not-json' WHERE number=(SELECT active FROM head)",
            [],
        )
        .unwrap();
    assert_eq!(changed, 1);
}

/// The active revision and the numbers listed.
fn revisions() -> (Value, Vec<Value>) {
    let listed = ok("GET", REVISIONS, None);
    let numbers = listed["revisions"].as_array().unwrap();
    let numbers = numbers.iter().map(|r| r["revision"].clone()).collect();
    (listed["active"].clone(), numbers)
}

#[test]
fn a_corrupt_active_revision_opens_in_recovery_and_restores_the_earlier_one() {
    let test = "a_corrupt_active_revision_opens_in_recovery_and_restores_the_earlier_one";
    let Some(step) = step() else {
        let dir = TempDir::new("recovery");
        common::first_run(dir.path());
        common::run(test, "write", dir.path());
        corrupt_active(dir.path());
        return common::run(test, "recover", dir.path());
    };
    open(&common::dir());
    match step.as_str() {
        "write" => {
            let text = common::source() + "\n# a second revision\n";
            let (status, op) = common::write_source(&text);
            assert_eq!((status, &op["status"]), (202, &json!("succeeded")), "{op}");
            assert_eq!(revisions().0, 2);
        }
        _ => recover(),
    }
}

/// In recovery honk answers only its four recovery routes; restoring revision 1, refused on another
/// head than the active one, brings it to standby, and the tunnel starts and stops.
fn recover() {
    assert_eq!(engine::state(), "recovery");
    assert_eq!(ok("GET", "/api/v1/runtime", None)["lifecycle"], "recovery");
    assert_eq!(revisions(), (json!(2), vec![json!(2), json!(1)]));
    let sources =
        json!({ "mode": "syntax", "sources": [{ "content": "routing { fallback: direct }" }] });
    assert_eq!(
        ok("POST", "/api/v1/config/validate", Some(sources))["valid"],
        true
    );
    assert_eq!(call("GET", "/api/v1/groups", None, &[]).0, 503);
    assert_eq!(call("GET", "/api/v1/runtime/settings", None, &[]).0, 503);
    let activate = format!("{REVISIONS}/1/activate");
    let moved = call("POST", &activate, None, &[("If-Match", "\"1\"")]);
    assert_eq!(
        (moved.0, &moved.1["error"]["code"]),
        (412, &json!("stale_revision"))
    );
    assert_eq!(engine::state(), "recovery");
    let (status, accepted) = call("POST", &activate, None, &[("If-Match", "\"2\"")]);
    assert_eq!(status, 202, "{accepted}");
    let restored = common::finished(&accepted);
    assert_eq!(restored["status"], "succeeded", "{restored}");
    assert_eq!(engine::state(), "standby");
    assert_eq!(revisions().0, 1);
    let (tun, _peer) = UnixDatagram::pair().unwrap();
    let started = engine::start_tunnel(
        tun.as_fd(),
        1500,
        "1.1.1.1:53",
        false,
        Arc::new(Allow),
        Arc::new(|_, _, _| None),
        None,
        "172.19.0.2",
    );
    assert_eq!(started, None);
    assert_eq!(engine::state(), "running");
    assert_eq!(engine::stop_tunnel().unwrap(), "standby");
}

#[test]
fn a_corrupt_only_revision_fails_open_with_json() {
    let test = "a_corrupt_only_revision_fails_open_with_json";
    let Some(step) = step() else {
        let dir = TempDir::new("no-earlier");
        common::first_run(dir.path());
        common::run(test, "open", dir.path());
        corrupt_active(dir.path());
        return common::run(test, "reopen", dir.path());
    };
    let dir = common::dir();
    if step == "open" {
        return open(&dir);
    }
    let failed = common::open_with(&dir, Default::default()).expect("open failed");
    let error: Value = serde_json::from_str(&failed).unwrap();
    assert!(error["kind"].is_string(), "{error}");
    assert!(error.get("summary").is_none(), "{error}");
    assert_eq!(engine::state(), "unopened");
}
