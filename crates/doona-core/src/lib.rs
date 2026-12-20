//! doona-Android's bridge to honk's embedded engine: the JNI surface of
//! `dev.doona.android.vpn.NativeCore` (`jni.rs`) over a plain Rust API ([`engine`]) that host
//! tests drive without a JVM, and the crash files of Rust panics (`diag`).

// honk's engine types nest deeply enough to pass the default limit when checked for `Sync`, as in
// honk-core itself.
#![recursion_limit = "256"]

mod bridge;
mod diag;
pub mod engine;
mod fallback_dns;
mod jni;
mod panics;
mod sse;
mod start_error;

#[cfg(test)]
pub(crate) mod testutil;
