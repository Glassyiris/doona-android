#!/bin/sh
# doona-core keeps no data path of its own: honk reads and writes the TUN descriptor and runs the only netstack. Fails
# when crates/doona-core
#   - has a tun/ or tunnel/ module;
#   - does packet I/O on a descriptor: libc read/write/readv/writev/recv*, tokio's AsyncFd, or from_raw_fd (the JNI
#     side duplicates the borrowed TUN descriptor with BorrowedFd::borrow_raw(..).try_clone_to_owned() and hands it on);
#   - depends directly on a userspace netstack or TUN crate (honk's own dependency on honk-netstack is not doona's).
# Override the crate root with $1 (the negative control points it at a planted tree).
set -eu
root=$(cd "$(dirname "$0")/../../.." && pwd)
crate=${1:-$root/crates/doona-core}
if [ ! -d "$crate/src" ]; then
    echo "check-no-netstack: missing source directory $crate/src" >&2
    exit 1
fi
if [ ! -f "$crate/Cargo.toml" ]; then
    echo "check-no-netstack: missing manifest $crate/Cargo.toml" >&2
    exit 1
fi

fail=0

report() {
    printf 'check-no-netstack: %s\n%s\n' "$1" "$2" >&2
    fail=1
}

modules=$(find "$crate/src" \( -name tun -o -name tunnel -o -name tun.rs -o -name tunnel.rs \) -print)
[ -z "$modules" ] || report 'a tun or tunnel module' "$modules"

set -- "$crate/src"
for extra in tests benches examples; do
    if [ -d "$crate/$extra" ]; then
        set -- "$@" "$crate/$extra"
    fi
done
if [ -f "$crate/build.rs" ]; then
    set -- "$@" "$crate/build.rs"
fi

io=''
io_rc=0
io=$(grep -rnE --include='*.rs' 'libc::(read|write|readv|writev|recv|recvfrom|recvmsg|recvmmsg)\b|\bAsyncFd\b|from_raw_fd' -- "$@") || io_rc=$?
if [ "$io_rc" -gt 1 ]; then
    printf 'check-no-netstack: grep failed (%s)\n' "$io_rc" >&2
    exit 2
fi
[ -z "$io" ] || report 'packet I/O on a descriptor' "$io"

crates='smoltcp|lwip|ipstack|netstack-smoltcp|honk-netstack|tun2proxy|tun-rs|tun|tokio-tun|etherparse'
deps=''
deps_rc=0
deps=$(grep -nE "^[[:space:]]*($crates)[[:space:]]*(=|\.)|^\[.*dependencies\.($crates)\]|package[[:space:]]*=[[:space:]]*[\"']($crates)[\"']" -- "$crate/Cargo.toml") || deps_rc=$?
if [ "$deps_rc" -gt 1 ]; then
    printf 'check-no-netstack: Cargo.toml scan failed (%s)\n' "$deps_rc" >&2
    exit 2
fi
[ -z "$deps" ] || report 'a netstack or TUN dependency' "$deps"

if [ "$fail" -ne 0 ]; then
    exit 1
fi
echo "check-no-netstack: doona-core has no TUN I/O and no netstack; honk owns the data path"
