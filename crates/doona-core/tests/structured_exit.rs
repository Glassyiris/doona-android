//! Structured `TunnelExitCode` + `os_errno` reporting on tunnel stop and failure watch.

mod common;

use common::{Allow, TempDir, ipv4_udp, open_seed};
use doonacore::engine;
use std::io::Write;
use std::net::{Shutdown, UdpSocket};
use std::os::fd::AsFd;
use std::os::unix::net::UnixStream;
use std::sync::Arc;
use std::time::Duration;

fn open_minimal(dir: &std::path::Path) {
    let seed = format!(
        "global {{\n nfqueue_enable: false\n dial_mode: ip\n data_dir: '{}'\n}}\n\
         routing {{ fallback: direct }}\n",
        dir.display()
    );
    open_seed(dir, &seed, None);
}

#[test]
fn peer_drop_and_write_fault_report_structured_exit_code_and_errno() {
    let test = "peer_drop_and_write_fault_report_structured_exit_code_and_errno";
    let Some(step) = common::step() else {
        let eof_dir = TempDir::new("exit-eof");
        common::run(test, "eof", eof_dir.path());
        let write_dir = TempDir::new("exit-write");
        common::run(test, "write_error", write_dir.path());
        return;
    };
    open_minimal(&common::dir());
    match step.as_str() {
        "eof" => assert_eof_exit(),
        _ => assert_write_error_exit(),
    }
}

fn assert_eof_exit() {
    let (tun, peer) = UnixStream::pair().unwrap();
    assert_eq!(
        engine::start_tunnel(
            tun.as_fd(),
            1500,
            "",
            false,
            Arc::new(Allow),
            Arc::new(|_, _, _| None),
            None,
            "172.19.0.2",
        ),
        None
    );
    drop(peer);
    let event: serde_json::Value =
        serde_json::from_str(&engine::await_tunnel_failure(0).unwrap()).unwrap();
    assert_eq!(event["epoch"], 1);
    assert_eq!(event["code"], "eof");
    assert!(event["os_errno"].is_null(), "{event}");
    assert_eq!(engine::stop_tunnel().unwrap(), "standby");
    assert_eq!(engine::tunnel_exit().as_deref(), Some("eof"));
}

fn assert_write_error_exit() {
    let (tun, mut peer) = UnixStream::pair().unwrap();
    let echo = UdpSocket::bind("127.0.0.1:0").unwrap();
    echo.set_read_timeout(Some(Duration::from_secs(3))).unwrap();
    assert_eq!(
        engine::start_tunnel(
            tun.as_fd(),
            1500,
            "",
            false,
            Arc::new(Allow),
            Arc::new(|_, _, _| None),
            None,
            "172.19.0.2",
        ),
        None
    );
    peer.write_all(&ipv4_udp(
        0x8413,
        [127, 0, 0, 1],
        echo.local_addr().unwrap().port(),
        b"ping",
    ))
    .unwrap();
    let mut buf = [0; 128];
    let (n, src) = echo.recv_from(&mut buf).unwrap();
    assert_eq!(&buf[..n], b"ping");
    // Shut down the peer's read half while keeping its write half open so honk's TUN write fails
    // with EPIPE instead of reading EOF first.
    peer.shutdown(Shutdown::Read).unwrap();
    echo.send_to(b"pong", src).unwrap();
    let event: serde_json::Value =
        serde_json::from_str(&engine::await_tunnel_failure(0).unwrap()).unwrap();
    assert_eq!(event["epoch"], 1);
    assert_eq!(event["code"], "write_error", "{event}");
    let os_errno = event["os_errno"]
        .as_i64()
        .expect("write_error carries numeric os_errno");
    assert_eq!(os_errno, i64::from(libc::EPIPE), "{event}");
    assert_eq!(engine::stop_tunnel().unwrap(), "standby");
    assert_eq!(
        engine::tunnel_exit().as_deref(),
        Some(format!("write_error os={}", libc::EPIPE).as_str())
    );
}
