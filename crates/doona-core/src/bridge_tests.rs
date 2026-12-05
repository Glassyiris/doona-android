use crate::bridge::{Bridge, Host, options};
use crate::testutil::TempDir;
use honk_core::embed::EmbedOptions;
use http::{HeaderMap, HeaderValue};
use serde_json::{Value, json};
use std::path::Path;
use std::process::Command;
use std::time::{Duration, Instant};

// honk owns process-wide networking, logging and data_dir. Each test needs its own process,
// not a mutex that leaves the preceding test's runtime or tracing subscriber installed.
pub(super) fn isolated(test: impl FnOnce()) {
    let name = std::thread::current().name().unwrap().to_owned();
    if std::env::var("DOONA_CASE").as_deref() == Ok(&name) {
        test();
        return;
    }
    let child = Command::new(std::env::current_exe().unwrap())
        .args(["--exact", &name, "--nocapture"])
        .env("DOONA_CASE", name.clone())
        .output()
        .unwrap();
    assert!(
        child.status.success() && String::from_utf8_lossy(&child.stdout).contains("1 passed"),
        "{name}: {}\n{}",
        String::from_utf8_lossy(&child.stdout),
        String::from_utf8_lossy(&child.stderr)
    );
}

pub(super) fn seed(dir: &Path) -> EmbedOptions {
    let path = dir.join("main.dae");
    let text = format!(
        "global {{\n nfqueue_enable: false\n data_dir: '{}'\n dial_mode: ip\n}}\nexperimental {{ native_api {{ enabled: true\n config_write: true }} }}\nrouting {{ fallback: direct }}\n",
        dir.display()
    );
    std::fs::write(&path, text).unwrap();
    options(
        dir.display().to_string(),
        path.display().to_string(),
        2,
        "[]",
    )
    .unwrap()
}

pub(super) fn get(core: &Bridge, path: &str) -> Value {
    let (status, body) = core.api("GET", path, None, HeaderMap::new()).unwrap();
    assert_eq!(status, 200, "{path}: {body}");
    serde_json::from_str(&body).unwrap()
}

#[test]
fn concurrent_open_without_disk_log() {
    isolated(|| {
        let dir = TempDir::new("live");
        let path = dir.path();
        let host = Host::default();
        let opts = seed(path);
        let mut missing = EmbedOptions::new(path, path.join("missing.dae"));
        missing.worker_threads = 4;
        assert!(host.open(|| Ok(missing)).is_err());
        let first = std::sync::Barrier::new(4);
        let opts = std::sync::Mutex::new(Some(opts));
        std::thread::scope(|scope| {
            let calls: Vec<_> = (0..4)
                .map(|_| {
                    scope.spawn(|| {
                        first.wait();
                        host.open(|| Ok(opts.lock().unwrap().take().expect("opened twice")))
                            .unwrap()
                    })
                })
                .collect();
            for call in calls {
                let result = call.join().unwrap();
                assert!(std::ptr::eq(host.get().unwrap(), result));
                assert_eq!(
                    serde_json::from_str::<Value>(result.opened).unwrap(),
                    json!({"mode":"live"})
                );
            }
        });
        assert!(
            !path.join("logs/honk.log").exists(),
            "embedded file logging leaked onto disk"
        );
    });
}

fn edit(core: &Bridge, check_errors: bool) {
    let config = get(core, "/api/v1/config");
    let source = &config["sources"][0];
    let path = format!("/api/v1/config/sources/{}", source["id"].as_str().unwrap());
    let data =
        json!({"content":format!("{}\n# new revision\n",source["content"].as_str().unwrap())})
            .to_string();
    let mut headers = HeaderMap::new();
    headers.insert(
        "if-match",
        format!("\"{}\"", source["content_sha256"].as_str().unwrap())
            .parse()
            .unwrap(),
    );
    if check_errors {
        assert_eq!(
            core.api("PUT", &path, Some(data.clone()), HeaderMap::new())
                .unwrap()
                .0,
            428
        );
        headers.insert("content-type", HeaderValue::from_static("text/plain"));
        assert_eq!(
            core.api("PUT", &path, Some(data.clone()), headers.clone())
                .unwrap()
                .0,
            415
        );
        headers.remove("content-type");
    }
    let (status, body) = core.api("PUT", &path, Some(data), headers).unwrap();
    assert_eq!(status, 202, "{body}");
    let op: Value = serde_json::from_str(&body).unwrap();
    let limit = Instant::now() + Duration::from_secs(5);
    loop {
        let progress = get(core, op["href"].as_str().unwrap());
        match progress["status"].as_str().unwrap() {
            "succeeded" => break,
            "queued" | "running" if Instant::now() < limit => {
                std::thread::sleep(Duration::from_millis(5))
            }
            _ => panic!("edit failed: {progress}"),
        }
    }
}

#[test]
fn standby_preserves_http_semantics() {
    isolated(|| {
        let dir = TempDir::new("standby");
        let host = Host::default();
        let core = host.open(|| Ok(seed(dir.path()))).unwrap();
        core.network_changed(r#"["127.0.0.1:53","[::1]:53"]"#)
            .unwrap();
        assert!(core.network_changed(r#"["not-a-server"]"#).is_err());
        assert_eq!(
            get(
                core,
                "/api/v1/x-honk/runtime/usage?granularity=hour&tz_offset_minutes=60"
            )["tz_offset_minutes"],
            60
        );
        assert_eq!(
            core.api("HEAD", "/api/v1/runtime", None, HeaderMap::new())
                .unwrap(),
            (200, String::new())
        );
        assert_eq!(
            core.api("GET", "/api/v1/missing", None, HeaderMap::new())
                .unwrap()
                .0,
            404
        );
        assert_eq!(
            core.api(
                "GET",
                "/api/v1/runtime",
                Some("null".into()),
                HeaderMap::new()
            )
            .unwrap()
            .0,
            400
        );
        edit(core, true);
    });
}

#[test]
fn bad_head_opens_recovery_not_an_exception() {
    isolated(|| {
        let dir = TempDir::new("recovery");
        let first = Host::default();
        edit(first.open(|| Ok(seed(dir.path()))).unwrap(), false);
        drop(first);
        let changed = Command::new("sqlite3").arg(dir.path().join("state/honk.db")).arg("UPDATE revision SET sources='not-json' WHERE number=(SELECT active FROM head); SELECT changes();").output().unwrap();
        assert!(changed.status.success());
        assert_eq!(changed.stdout, b"1\n");
        let host = Host::default();
        let core = host.open(|| Ok(seed(dir.path()))).unwrap();
        let result: Value = serde_json::from_str(core.opened).unwrap();
        assert_eq!(result["mode"], "recovery");
        assert_eq!(result["error"]["code"], "invalid_active_revision");
        assert!(
            result["error"]["message"]
                .as_str()
                .is_some_and(|s| !s.is_empty())
        );
        assert_eq!(get(core, "/api/v1/runtime")["lifecycle"], "recovery");
        assert_eq!(get(core, "/api/v1/x-honk/config/revisions")["active"], 2);
        assert_eq!(
            core.api("GET", "/api/v1/groups", None, HeaderMap::new())
                .unwrap()
                .0,
            503
        );
    });
}
