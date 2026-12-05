use super::tests::{crashes, panic_on, read};
use super::tests_crash::app_lock;
use super::{Crashes, crash};
use std::io::{BufRead, BufReader, Read, Write};
use std::process::{Command, Stdio};
use std::sync::Arc;

#[test]
fn another_process_holds_the_app_lock_and_advances_the_mark() {
    const DIR: &str = "DOONA_CRASH_LOCK_CHILD";
    const MARK: u64 = 9_100_000_000_000;
    if let Some(path) = std::env::var_os(DIR) {
        let path = std::path::PathBuf::from(path);
        let _lock = app_lock(&path);
        println!("LOCKED");
        std::io::stdout().flush().unwrap();
        std::io::stdin().read_exact(&mut [0]).unwrap();
        std::fs::write(path.join(".core.mark"), MARK.to_string()).unwrap();
        return;
    }
    let (dir, files) = crashes("process-lock");
    let at = dir.path().join(crash::DIR);
    std::fs::create_dir_all(&at).unwrap();
    let mut child = Command::new(std::env::current_exe().unwrap())
        .args([
            "--exact",
            std::thread::current().name().unwrap(),
            "--nocapture",
        ])
        .env(DIR, &at)
        .stdin(Stdio::piped())
        .stdout(Stdio::piped())
        .spawn()
        .unwrap();
    let mut output = BufReader::new(child.stdout.take().unwrap());
    let mut line = String::new();
    while !line.ends_with("LOCKED\n") {
        line.clear();
        assert_ne!(output.read_line(&mut line).unwrap(), 0);
    }
    let refused = panic_on(&files, || panic!("token=private"));
    child.stdin.take().unwrap().write_all(b"x").unwrap();
    assert!(child.wait().unwrap().success());
    assert_eq!(refused, Err(std::io::ErrorKind::TimedOut));
    let restarted = Arc::new(Crashes::new(at));
    assert_eq!(
        panic_on(&restarted, || panic!("https://private.invalid")),
        Ok(true)
    );
    let only = restarted.list();
    assert_eq!(only.len(), 1);
    assert_eq!(only[0].name, format!("{}.txt", MARK + 1));
    assert!(!read(&dir, &only[0].name).contains("private.invalid"));
}
