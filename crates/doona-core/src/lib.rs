//! Android JNI host for honk's embedded runtime. The same bridge runs in Linux host tests.
#![cfg(any(target_os = "linux", target_os = "android"))]
// Proving Sync for the process singleton traverses honk's nested flow observers.
#![recursion_limit = "256"]

mod bridge;
mod capture;
pub mod diag;
mod jni;
mod panics;
mod protect;
mod request;

#[cfg(test)]
mod testutil;

type Result<T, E = Box<dyn std::error::Error + Send + Sync>> = std::result::Result<T, E>;
