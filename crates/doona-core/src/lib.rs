//! Android JNI host for honk's embedded runtime. The same bridge runs in Linux host tests.
#![cfg(any(target_os = "linux", target_os = "android"))]
// Proving Sync for the process singleton traverses honk's nested flow observers.
#![recursion_limit = "256"]

mod bridge;
mod capture;
pub mod diag;
mod fallback_dns;
mod jni;
mod panics;
mod protect;
mod request;
mod start_error;

#[cfg(all(test, target_os = "linux"))]
mod bridge_tests;
#[cfg(all(test, target_os = "linux"))]
mod capture_tests;

#[cfg(test)]
mod testutil;

type Result<T, E = Box<dyn std::error::Error + Send + Sync>> = std::result::Result<T, E>;
