//! The crash files the panic hook writes (`crash.rs`), in the directory `open` names, under the
//! lock the app's `CrashFiles.kt` takes too (`crash_dir.rs`).

pub(crate) mod crash;
mod crash_dir;
mod place;
mod stack;

use std::time::{SystemTime, UNIX_EPOCH};

pub(crate) fn now_ms() -> i64 {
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
