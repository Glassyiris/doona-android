#!/bin/sh
# Negative control for tools/check-no-netstack.sh: a clean thin-bridge crate passes (including when target/ holds
# generated files), every planted TUN module, packet I/O call, direct/aliased netstack dependency, or missing crate
# layout fails with a diagnostic, and the real crates/doona-core passes.
set -eu
here=$(cd "$(dirname "$0")" && pwd)
gate="$here/check-no-netstack.sh"
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT

make_clean_crate() {
    dir=$1
    mkdir -p "$dir/src"
    cat > "$dir/Cargo.toml" <<'TOML'
[package]
name = "doona-core"
version = "0.1.0"
edition = "2024"

[dependencies]
libc = "0.2"
serde = "1"
TOML
    cat > "$dir/src/lib.rs" <<'RS'
use std::os::fd::BorrowedFd;

pub fn borrow(fd: i32) -> BorrowedFd<'static> {
    unsafe { BorrowedFd::borrow_raw(fd) }
}
RS
}

expect_pass() {
    label=$1
    dir=$2
    if out=$("$gate" "$dir" 2>&1); then
        echo "ok: $label"
    else
        printf 'FAIL: %s was refused:\n%s\n' "$label" "$out" >&2
        exit 1
    fi
}

expect_fail() {
    label=$1
    want=$2
    dir=$3
    if out=$("$gate" "$dir" 2>&1); then
        printf 'FAIL: %s unexpectedly passed:\n%s\n' "$label" "$out" >&2
        exit 1
    fi
    case $out in
        *"$want"*) echo "ok: $label" ;;
        *)
            printf 'FAIL: %s did not mention %s:\n%s\n' "$label" "$want" "$out" >&2
            exit 1
            ;;
    esac
}

# 1. Clean thin-bridge crate passes.
make_clean_crate "$tmp/clean"
expect_pass "clean thin-bridge crate passes" "$tmp/clean"

# 2. target/ artifacts containing forbidden tokens are ignored.
make_clean_crate "$tmp/target-ignored"
mkdir -p "$tmp/target-ignored/target"
cat > "$tmp/target-ignored/target/generated.rs" <<'RS'
fn generated(fd: i32) {
    let _ = from_raw_fd(fd);
    let _ = libc::read(fd, std::ptr::null_mut(), 0);
}
RS
expect_pass "target/generated.rs with forbidden tokens is ignored" "$tmp/target-ignored"

# 3. Planted src/tun/mod.rs fails.
make_clean_crate "$tmp/tun-dir"
mkdir -p "$tmp/tun-dir/src/tun"
printf 'pub fn open() {}\n' > "$tmp/tun-dir/src/tun/mod.rs"
expect_fail "planted src/tun/mod.rs fails" "a tun or tunnel module" "$tmp/tun-dir"

# 4. Planted src/tunnel.rs fails.
make_clean_crate "$tmp/tunnel-file"
printf 'pub fn run() {}\n' > "$tmp/tunnel-file/src/tunnel.rs"
expect_fail "planted src/tunnel.rs fails" "a tun or tunnel module" "$tmp/tunnel-file"

# 5. Planted packet I/O tokens in src/lib.rs fail individually.
make_clean_crate "$tmp/io-from-raw-fd"
printf 'fn bad(fd: i32) { let _ = from_raw_fd(fd); }\n' >> "$tmp/io-from-raw-fd/src/lib.rs"
expect_fail "planted from_raw_fd in src/lib.rs fails" "packet I/O on a descriptor" "$tmp/io-from-raw-fd"

make_clean_crate "$tmp/io-libc-read"
printf 'fn bad(fd: i32) { let _ = libc::read(fd, std::ptr::null_mut(), 0); }\n' >> "$tmp/io-libc-read/src/lib.rs"
expect_fail "planted libc::read in src/lib.rs fails" "packet I/O on a descriptor" "$tmp/io-libc-read"

make_clean_crate "$tmp/io-async-fd"
printf 'fn bad(_: AsyncFd<i32>) {}\n' >> "$tmp/io-async-fd/src/lib.rs"
expect_fail "planted AsyncFd in src/lib.rs fails" "packet I/O on a descriptor" "$tmp/io-async-fd"

# Managed paths outside src/ (build.rs and tests/) are scanned too.
make_clean_crate "$tmp/io-build-rs"
printf 'fn main() { let _ = from_raw_fd(0); }\n' > "$tmp/io-build-rs/build.rs"
expect_fail "planted from_raw_fd in build.rs fails" "packet I/O on a descriptor" "$tmp/io-build-rs"

make_clean_crate "$tmp/io-tests"
mkdir -p "$tmp/io-tests/tests"
printf 'fn t() { let _ = libc::recvmsg(0, std::ptr::null_mut(), 0); }\n' > "$tmp/io-tests/tests/io.rs"
expect_fail "planted libc::recvmsg in tests/ fails" "packet I/O on a descriptor" "$tmp/io-tests"

# 6. Direct netstack dependency in Cargo.toml fails.
make_clean_crate "$tmp/dep-direct"
printf 'honk-netstack = "0.1"\n' >> "$tmp/dep-direct/Cargo.toml"
expect_fail "direct honk-netstack dependency fails" "a netstack or TUN dependency" "$tmp/dep-direct"

# 7. Aliased netstack dependency in Cargo.toml fails.
make_clean_crate "$tmp/dep-aliased"
printf 'foo = { package = "smoltcp", version = "0.12" }\n' >> "$tmp/dep-aliased/Cargo.toml"
expect_fail "aliased smoltcp dependency fails" "a netstack or TUN dependency" "$tmp/dep-aliased"

# 8. Missing Cargo.toml fails.
make_clean_crate "$tmp/no-manifest"
rm "$tmp/no-manifest/Cargo.toml"
expect_fail "missing Cargo.toml fails" "missing manifest" "$tmp/no-manifest"

# 9. Missing src/ fails.
make_clean_crate "$tmp/no-src"
rm -rf "$tmp/no-src/src"
expect_fail "missing src/ fails" "missing source directory" "$tmp/no-src"

# Real crate passes.
"$gate" > /dev/null
echo "check-no-netstack negative control: all cases verified and crates/doona-core passes"
