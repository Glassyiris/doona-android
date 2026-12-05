//! Crash files shared with Android's CrashFiles: one directory, lock and monotonic mark.
pub(crate) mod crash;
mod crash_dir;
mod place;
mod stack;

pub use crash::Crashes;
use std::time::{SystemTime, UNIX_EPOCH};

#[derive(Debug)]
pub struct CrashFile {
    pub name: String,
    pub bytes: u64,
}

fn now_ms() -> i64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map_or(0, |d| i64::try_from(d.as_millis()).unwrap_or(i64::MAX))
}

#[cfg(test)]
mod tests;
#[cfg(test)]
mod tests_crash;
#[cfg(test)]
mod tests_dir;
#[cfg(all(test, target_os = "linux"))]
mod tests_process;
