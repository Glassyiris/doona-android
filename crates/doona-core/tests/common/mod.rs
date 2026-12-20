//! What the host tests share: each test's steps run in child processes of the test binary, as
//! honk's engine is one per process; a data directory set up as the app sets it up on first run;
//! and the API's answers as JSON.

#![allow(dead_code)]

use doonacore::engine::{self, Options};
use honk_core::embed::{NetworkResolver, SocketPurpose, ThreadHooks};
use honk_outbound::util::SocketProtector;
use serde_json::Value;
use sha2::{Digest, Sha256};
use std::fs;
use std::io;
use std::os::fd::RawFd;
use std::path::{Path, PathBuf};
use std::process::Command;
use std::sync::OnceLock;
use std::time::{Duration, Instant};

/// Socket protector that permits every fd regardless of purpose.
pub struct Allow;

impl SocketProtector for Allow {
    fn protect(&self, _: RawFd) -> io::Result<()> {
        Ok(())
    }

    fn protect_for(&self, _: RawFd, _: SocketPurpose) -> io::Result<()> {
        Ok(())
    }
}

pub fn checksum_words(bytes: &[u8]) -> u32 {
    bytes
        .chunks(2)
        .map(|b| u16::from_be_bytes([b[0], b.get(1).copied().unwrap_or(0)]) as u32)
        .sum()
}

pub fn checksum_finish(mut sum: u32) -> [u8; 2] {
    while sum > 0xffff {
        sum = (sum & 0xffff) + (sum >> 16);
    }
    (!(sum as u16)).to_be_bytes()
}

pub fn ip_checksum(bytes: &[u8]) -> [u8; 2] {
    checksum_finish(checksum_words(bytes))
}

/// Builds a minimal IPv4/UDP datagram from `192.0.2.7:src_port` to `dst_ip:dst_port` (zero UDP checksum).
pub fn ipv4_udp(src_port: u16, dst_ip: [u8; 4], dst_port: u16, payload: &[u8]) -> Vec<u8> {
    let udp_len = (8 + payload.len()) as u16;
    let total_len = 20 + udp_len;
    let mut pkt = vec![
        0x45,
        0,
        (total_len >> 8) as u8,
        total_len as u8,
        0,
        0,
        0,
        0,
        64,
        17,
        0,
        0,
        192,
        0,
        2,
        7,
        dst_ip[0],
        dst_ip[1],
        dst_ip[2],
        dst_ip[3],
    ];
    let csum = ip_checksum(&pkt);
    pkt[10..12].copy_from_slice(&csum);
    pkt.extend_from_slice(&src_port.to_be_bytes());
    pkt.extend_from_slice(&dst_port.to_be_bytes());
    pkt.extend_from_slice(&udp_len.to_be_bytes());
    pkt.extend_from_slice(&[0, 0]);
    pkt.extend_from_slice(payload);
    pkt
}

/// Writes `seed` to `dir/initial.dae` and opens the engine against `dir`, asserting success.
pub fn open_seed(dir: &Path, seed: &str, network_resolver: Option<NetworkResolver>) {
    let config = dir.join("initial.dae");
    fs::write(&config, seed).unwrap();
    assert_eq!(
        engine::open(Options {
            data_dir: dir.into(),
            crash_dir: dir.join("crash"),
            config,
            worker_threads: 2,
            hooks: ThreadHooks::default(),
            network_resolver,
        }),
        None
    );
}

const STEP: &str = "DOONA_TEST_STEP";
const DIR: &str = "DOONA_TEST_DIR";
const APP: &str = concat!(
    env!("CARGO_MANIFEST_DIR"),
    "/../../android/doona-android/app/src/main/resources/dev/doona/android"
);
pub const REVISIONS: &str = "/api/v1/x-honk/config/revisions";

/// The step this process runs, in a child; none in the parent.
pub fn step() -> Option<String> {
    std::env::var(STEP).ok()
}

/// The directory the parent gave its children.
pub fn dir() -> PathBuf {
    PathBuf::from(std::env::var(DIR).expect("a child step has a directory"))
}

/// Runs `test`'s `step` in a child process of this binary, on `dir`, and waits for it to pass.
pub fn run(test: &str, step: &str, dir: &Path) {
    let exe = std::env::current_exe().unwrap();
    let status = Command::new(exe)
        .args([test, "--exact", "--nocapture", "--test-threads=1"])
        .env(STEP, step)
        .env(DIR, dir)
        .status()
        .unwrap();
    assert!(status.success(), "{test}: step {step} failed");
}

/// A fresh directory under cargo's temp dir for integration tests, removed on drop.
pub struct TempDir(PathBuf);

impl TempDir {
    pub fn new(tag: &str) -> TempDir {
        let dir =
            Path::new(env!("CARGO_TARGET_TMPDIR")).join(format!("{tag}-{}", std::process::id()));
        let _ = fs::remove_dir_all(&dir);
        fs::create_dir_all(&dir).unwrap();
        TempDir(dir)
    }

    pub fn path(&self) -> &Path {
        &self.0
    }
}

impl Drop for TempDir {
    fn drop(&mut self) {
        let _ = fs::remove_dir_all(&self.0);
    }
}

/// The data directory under a test's directory, honk's `data_dir`.
pub fn data(dir: &Path) -> PathBuf {
    dir.join("honk")
}

/// The crash directory under a test's directory.
pub fn crash(dir: &Path) -> PathBuf {
    dir.join("crash")
}

/// Sets up `dir` as the app does before its first open: the pinned geo files and `initial.dae`,
/// the app's header with the data directory followed by the `cn-direct` template. In the parent:
/// it fetches the geo files once.
pub fn first_run(dir: &Path) {
    let data = data(dir);
    fs::create_dir_all(&data).unwrap();
    fs::create_dir_all(crash(dir)).unwrap();
    let geo = geo();
    for name in ["geoip.dat", "geosite.dat"] {
        fs::copy(geo.join(name), data.join(name)).unwrap();
    }
    let head = fs::read_to_string(format!("{APP}/honk/initial-head.dae")).unwrap();
    let template = fs::read_to_string(format!("{APP}/templates/cn-direct.dae")).unwrap();
    let head = head.replace("@DATA_DIR@", data.to_str().unwrap());
    fs::write(data.join("initial.dae"), head + &template).unwrap();
}

/// Opens the engine on `dir` as the app does, with `hooks`; answers `open`'s error JSON.
pub fn open_with(dir: &Path, hooks: ThreadHooks) -> Option<String> {
    let data = data(dir);
    engine::open(Options {
        config: data.join("initial.dae"),
        data_dir: data,
        crash_dir: crash(dir),
        worker_threads: 2,
        hooks,
        network_resolver: None,
    })
}

/// Opens the engine on `dir` and asserts it opened.
pub fn open(dir: &Path) {
    let failed = open_with(dir, ThreadHooks::default());
    assert_eq!(failed, None, "open failed");
}

/// The geo files `geo-pins.json` pins, fetched once into cargo's temp dir and checked.
fn geo() -> PathBuf {
    static GEO: OnceLock<PathBuf> = OnceLock::new();
    GEO.get_or_init(|| {
        let pins = concat!(env!("CARGO_MANIFEST_DIR"), "/tools/geo-pins.json");
        let pins: Value = serde_json::from_str(&fs::read_to_string(pins).unwrap()).unwrap();
        let dir = Path::new(env!("CARGO_TARGET_TMPDIR")).join("geo");
        fs::create_dir_all(&dir).unwrap();
        for (name, pin) in pins["files"].as_object().unwrap() {
            let sha = pin["sha256"].as_str().unwrap();
            let path = dir.join(name);
            if fs::read(&path).is_ok_and(|bytes| sha256(&bytes) == sha) {
                continue;
            }
            let part = dir.join(format!("{name}.{}", std::process::id()));
            let url = pin["source"].as_str().unwrap();
            let fetched = Command::new("curl")
                .args(["-fsSL", "--retry", "3", "-o"])
                .arg(&part)
                .arg(url)
                .status()
                .unwrap();
            assert!(fetched.success(), "fetching {url}");
            assert_eq!(sha256(&fs::read(&part).unwrap()), sha, "{name}");
            fs::rename(&part, &path).unwrap();
        }
        dir
    })
    .clone()
}

fn sha256(bytes: &[u8]) -> String {
    Sha256::digest(bytes)
        .iter()
        .map(|b| format!("{b:02x}"))
        .collect()
}

/// An API call through the engine: the status and the body as JSON (text when it is not).
pub fn call(
    method: &str,
    path: &str,
    body: Option<Value>,
    headers: &[(&str, &str)],
) -> (u16, Value) {
    let headers: Vec<(String, String)> = headers
        .iter()
        .map(|(n, v)| ((*n).to_owned(), (*v).to_owned()))
        .collect();
    let reply = engine::api(method, path, body.map(|b| b.to_string()), &headers).unwrap();
    let body = serde_json::from_str(&reply.body).unwrap_or(Value::String(reply.body));
    (reply.status, body)
}

/// A call that must succeed; its body.
pub fn ok(method: &str, path: &str, body: Option<Value>) -> Value {
    let (status, value) = call(method, path, body, &[]);
    assert!(
        (200..300).contains(&status),
        "{method} {path}: {status} {value}"
    );
    value
}

/// Waits for an accepted operation to end; its last state.
pub fn finished(accepted: &Value) -> Value {
    let href = accepted["href"]
        .as_str()
        .unwrap_or_else(|| panic!("no operation: {accepted}"));
    let until = Instant::now() + Duration::from_secs(10);
    loop {
        let op = ok("GET", href, None);
        match op["status"].as_str() {
            Some("queued" | "running") if Instant::now() < until => {
                std::thread::sleep(Duration::from_millis(10));
            }
            _ => return op,
        }
    }
}

/// Replaces the first configuration source's text; the operation's last state, or the refusal.
pub fn write_source(content: &str) -> (u16, Value) {
    let config = ok("GET", "/api/v1/config", None);
    let source = &config["sources"][0];
    let path = format!("/api/v1/config/sources/{}", source["id"].as_str().unwrap());
    let etag = format!("\"{}\"", source["content_sha256"].as_str().unwrap());
    let body = serde_json::json!({ "content": content });
    match call("PUT", &path, Some(body), &[("if-match", &etag)]) {
        (202, accepted) => (202, finished(&accepted)),
        refused => refused,
    }
}

/// The first source's text.
pub fn source() -> String {
    let config = ok("GET", "/api/v1/config", None);
    config["sources"][0]["content"].as_str().unwrap().to_owned()
}
