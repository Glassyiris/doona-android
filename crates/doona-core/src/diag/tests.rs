//! The crash files: their cap, their order, a repeated location, and what a formatted message
//! keeps.

use super::crash::{self, Crashes, MAX_BYTES, MAX_FILES};
use super::place::{Module, Place, place, version_of};
use crate::testutil::TempDir;
use std::fs;
use std::sync::Arc;

/// The crash directory under a test's directory.
pub(super) const DIR: &str = "crash";

/// Panics on a thread whose panics go to `files`, and waits for it.
pub(super) fn panic_on(files: &Arc<Crashes>, panic: fn()) {
    crate::panics::install();
    let target = Arc::downgrade(files);
    let ended = std::thread::spawn(move || {
        crash::report_here(&target);
        panic();
    })
    .join();
    assert!(ended.is_err());
}

pub(super) fn crashes(tag: &str) -> (TempDir, Arc<Crashes>) {
    let dir = TempDir::new(tag);
    let files = Arc::new(Crashes::new(dir.path().join(DIR)));
    (dir, files)
}

pub(super) fn read(dir: &TempDir, name: &str) -> String {
    fs::read_to_string(dir.path().join(DIR).join(name)).unwrap()
}

#[test]
fn a_panic_writes_its_message_location_and_build_once_per_location() {
    let (dir, files) = crashes("diag-crash");
    let literal: fn() = || panic!("a literal message");
    panic_on(&files, literal);
    panic_on(&files, literal);
    let files = files.list();
    assert_eq!(files.len(), 1, "{files:?}");
    let text = read(&dir, &files[0].name);
    assert_eq!(files[0].bytes, u64::try_from(text.len()).unwrap());
    assert!(text.starts_with("source: core\natEpochMs: "), "{text}");
    let version = format!("\nversion: {} ", env!("CARGO_PKG_VERSION"));
    assert!(text.contains(&version), "{text}");
    assert!(text.contains("\nthread: other\n"), "{text}");
    assert!(text.contains("\nlocation: src/diag/tests.rs:"), "{text}");
    let message = "\nmessage: panic in doonacore::diag::tests\n\nbacktrace:\n0 ";
    assert!(text.contains(message), "{text}");
}

#[test]
fn the_directory_keeps_the_newest_five_files() {
    let (dir, files) = crashes("diag-crash-cap");
    let panics: [fn(); 7] = [
        || panic!("first"),
        || panic!("second"),
        || panic!("third"),
        || panic!("fourth"),
        || panic!("fifth"),
        || panic!("sixth"),
        || panic!("seventh"),
    ];
    let location = |name: &str| {
        let text = read(&dir, name);
        let at = text.lines().find_map(|l| l.strip_prefix("location: "));
        at.unwrap().to_owned()
    };
    let mut written = Vec::new();
    for panic in panics {
        panic_on(&files, panic);
        written.push(location(&files.list().last().unwrap().name));
    }
    let files = files.list();
    assert_eq!(files.len(), MAX_FILES);
    let kept: Vec<String> = files.iter().map(|f| location(&f.name)).collect();
    assert_eq!(kept, written[2..]);
}

#[test]
fn a_place_names_its_crate_module_and_version() {
    let ours = |file, module| Place::Ours { file, module };
    let theirs = |dir, module| Place::Theirs { dir, module };
    for (file, at, shown) in [
        ("src/api.rs", ours("src/api.rs", "api"), "doonacore::api"),
        ("src/lib.rs", ours("src/lib.rs", ""), "doonacore"),
        (
            "src/api/mod.rs",
            ours("src/api/mod.rs", "api"),
            "doonacore::api",
        ),
        (
            "/home/u/code/doona/crates/doona-core/src/diag/crash.rs",
            ours("src/diag/crash.rs", "diag/crash"),
            "doonacore::diag::crash",
        ),
        (
            "/home/u/.cargo/registry/src/index.crates.io-1949cf8c6b5b557f/tokio-1.47.1/src/runtime/park.rs",
            theirs("tokio-1.47.1", "runtime/park"),
            "tokio::runtime::park",
        ),
        (
            "/home/u/.cargo/git/checkouts/honk-5f/8919784/crates/honk-outbound/src/lib.rs",
            theirs("honk-outbound", ""),
            "honk_outbound",
        ),
        (
            "/rustc/abc/library/core/src/option.rs",
            theirs("core", "option"),
            "core::option",
        ),
        (
            "/home/u/target/release/build/doona-core-1f/out/cn.rs",
            Place::Unknown,
            "unknown",
        ),
        ("/home/user name/src/a b.rs", Place::Unknown, "unknown"),
    ] {
        assert_eq!(place(file), at, "{file}");
        assert_eq!(Module(&at).to_string(), shown, "{file}");
    }
    for (dir, split) in [
        ("tokio-1.47.1", ("tokio", Some("1.47.1"))),
        ("sha-1-0.10.6", ("sha-1", Some("0.10.6"))),
        ("rustls-0.23.0-alpha.1", ("rustls", Some("0.23.0-alpha.1"))),
        ("honk-outbound", ("honk-outbound", None)),
        ("core", ("core", None)),
    ] {
        assert_eq!(version_of(dir), split, "{dir}");
    }
}

#[test]
fn a_file_holds_at_most_its_cap() {
    let mut text = String::with_capacity(MAX_BYTES);
    let mut bounded = crash::Bounded(&mut text);
    assert!(std::fmt::Write::write_str(&mut bounded, &"a".repeat(MAX_BYTES - 1)).is_ok());
    assert!(std::fmt::Write::write_str(&mut bounded, "é").is_err());
    assert_eq!(text.len(), MAX_BYTES - 1, "no half character");
}

/// Panics on a thread named `name` whose panics go to `files`; answers what the hook allocated.
fn panic_measured(
    files: &Arc<Crashes>,
    name: &str,
    panic: impl FnOnce() + Send + std::panic::UnwindSafe + 'static,
) -> usize {
    crate::panics::install();
    let target = Arc::downgrade(files);
    let thread = std::thread::Builder::new().name(name.to_owned());
    let run = move || {
        crash::report_here(&target);
        assert!(std::panic::catch_unwind(panic).is_err());
        crash::hook_allocated()
    };
    thread.spawn(run).unwrap().join().unwrap()
}

fn message(text: &str) -> &str {
    text.lines()
        .find_map(|l| l.strip_prefix("message: "))
        .unwrap()
}

/// ARCH D21: a message the core did not write, literal or formatted, and a thread's name never
/// reach the file.
#[test]
fn a_dependency_s_message_and_a_thread_s_name_stay_out() {
    let (dir, files) = crashes("diag-crash-d21");
    panic_measured(&files, "Paris-abc123", || {
        panic!("https://sub.example/api?token=abc123")
    });
    panic_measured(&files, "Paris-abc123", || {
        let (token, node, port) = ("abc123", "Paris", 443);
        panic!("token {token} node {node} port {port}")
    });
    let files = files.list();
    assert_eq!(files.len(), 2, "{files:?}");
    for file in files {
        let text = read(&dir, &file.name);
        for leak in [
            "abc123",
            "sub.example",
            "token",
            "Paris",
            "https",
            "port 443",
        ] {
            assert!(!text.contains(leak), "{leak}: {text}");
        }
        assert_eq!(message(&text), "panic in doonacore::diag::tests", "{text}");
        assert!(text.contains("\nthread: other\n"), "{text}");
    }
}

/// A backtrace is a list of offsets in named objects: no path, no symbol.
#[test]
fn a_backtrace_holds_module_offsets_and_no_path() {
    let (dir, files) = crashes("diag-crash-offsets");
    panic_on(&files, || panic!("traced"));
    let text = read(&dir, &files.list()[0].name);
    println!("{text}");
    let trace = text.split("\n\nbacktrace:\n").nth(1).unwrap();
    let frames: Vec<&str> = trace.lines().collect();
    assert!(frames.len() >= 3, "{trace}");
    for (i, frame) in frames.iter().enumerate() {
        let parts: Vec<&str> = frame.split(' ').collect();
        let offset = parts.get(2).and_then(|o| o.strip_prefix("0x"));
        let good = parts.len() == 3
            && parts[0] == i.to_string()
            && !parts[1].is_empty()
            && !parts[1].contains('/')
            && offset.is_some_and(|o| u64::from_str_radix(o, 16).is_ok());
        assert!(good, "{frame}\n{trace}");
    }
}

/// Two panics at once never leave more than five files.
#[test]
fn concurrent_publishes_keep_five_files() {
    let (dir, files) = crashes("diag-crash-race");
    let crashes = &files;
    for round in 0..20 {
        let barrier = std::sync::Barrier::new(8);
        std::thread::scope(|s| {
            for _ in 0..8 {
                s.spawn(|| {
                    barrier.wait();
                    crashes.save("source: core\n").unwrap();
                });
            }
        });
        let n = fs::read_dir(dir.path().join(DIR)).unwrap();
        let n = n
            .filter(|e| e.as_ref().unwrap().file_name() != ".lock")
            .count();
        assert!(n <= MAX_FILES, "round {round}: {n} files");
    }
}

/// A full disk leaves the directory as it was, and the location is tried again.
#[test]
fn a_failed_write_leaves_no_file_and_is_tried_again() {
    use std::sync::atomic::Ordering::Relaxed;
    let (dir, files) = crashes("diag-crash-full");
    let at = dir.path().join(DIR);
    fs::create_dir_all(&at).unwrap();
    let old = ["1.txt", "2.txt", "3.txt", "4.txt", "5.txt"];
    for name in old {
        fs::write(at.join(name), name).unwrap();
    }
    let crashes = &files;
    crashes.full_after.store(10, Relaxed);
    let site: fn() = || panic!("debugFault");
    panic_on(&files, site);
    let mut present: Vec<String> = fs::read_dir(&at)
        .unwrap()
        .map(|e| e.unwrap().file_name().into_string().unwrap())
        .filter(|n| n != ".lock")
        .collect();
    present.sort();
    assert_eq!(present, old, "nothing evicted, no part left");
    crashes.full_after.store(0, Relaxed);
    panic_on(&files, site);
    let names: Vec<String> = crashes.list().into_iter().map(|f| f.name).collect();
    assert_eq!(names[..4], old[1..], "not taken for a repeat");
    assert_eq!(
        message(&read(&dir, &names[4])),
        "panic in doonacore::diag::tests"
    );
}

/// The hook copies nothing of a payload: a 4 MiB message costs it no more than a short one.
#[test]
fn a_huge_payload_costs_the_hook_no_copy() {
    let (_dir, files) = crashes("diag-crash-huge");
    let huge: &'static str = Box::leak("x".repeat(4 << 20).into_boxed_str());
    let allocated = panic_measured(&files, "honk-embed", move || std::panic::panic_any(huge));
    assert!(allocated < 64 * 1024, "{allocated}");
}

/// A panic raised while its thread holds the crash files writes none, and does not wait on them.
#[test]
fn a_panic_holding_the_files_writes_none() {
    let (_dir, files) = crashes("diag-crash-held");
    crate::panics::install();
    let target = Arc::downgrade(&files);
    let inner = Arc::clone(&files);
    let ended = std::thread::spawn(move || {
        crash::report_here(&target);
        inner.holding(|| panic!("debugFault"));
    })
    .join();
    assert!(ended.is_err());
    assert!(files.list().is_empty());
}
