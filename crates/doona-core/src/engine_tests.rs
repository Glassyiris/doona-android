use super::*;
use crate::testutil::TempDir;
use std::io::{Read, Write};
use std::net::UdpSocket;
use std::os::fd::{AsFd, RawFd};
use std::os::unix::net::UnixStream;
use std::sync::mpsc;
use std::time::Duration;

struct Allow;
impl SocketProtector for Allow {
    fn protect(&self, _: RawFd) -> io::Result<()> {
        Ok(())
    }

    fn protect_for(&self, _: RawFd, _: honk_core::embed::SocketPurpose) -> io::Result<()> {
        Ok(())
    }
}

// A single IPv4/UDP fixture, not a TUN driver. IPv4 permits a zero UDP checksum.
fn packet(port: u16) -> [u8; 32] {
    let mut ip = [
        0x45, 0, 0, 32, 0, 1, 0, 0, 64, 17, 0x39, 0xc4, 192, 0, 2, 7, 127, 0, 0, 1, 0x84, 0x13, 0,
        0, 0, 12, 0, 0, b'p', b'i', b'n', b'g',
    ];
    ip[22..24].copy_from_slice(&port.to_be_bytes());
    ip
}

fn exchange(peer: &mut UnixStream) {
    let echo = UdpSocket::bind("127.0.0.1:0").unwrap();
    echo.set_read_timeout(Some(Duration::from_secs(3))).unwrap();
    peer.write_all(&packet(echo.local_addr().unwrap().port()))
        .unwrap();
    let mut buf = [0; 1500];
    let (n, source) = echo.recv_from(&mut buf).unwrap();
    assert_eq!(&buf[..n], b"ping");
    echo.send_to(b"pong", source).unwrap();
    let n = peer.read(&mut buf).unwrap();
    assert!(buf[..n].ends_with(b"pong"));
}

#[test]
fn failed_usage_flush_keeps_a_stopped_tunnel() {
    let dir = TempDir::new("failed-flush");
    let config = dir.path().join("initial.dae");
    std::fs::write(&config, format!("global {{\n nfqueue_enable: false\n dial_mode: ip\n data_dir: '{}'\n}}\nrouting {{ fallback: direct }}\n", dir.path().display())).unwrap();
    assert_eq!(
        open(Options {
            data_dir: dir.path().into(),
            crash_dir: dir.path().join("crash"),
            config,
            worker_threads: 2,
            hooks: Default::default(),
            network_resolver: None,
        }),
        None
    );
    // The engine is the process's one, so its streams are checked here too.
    streams_resume_and_close();
    let (tun, mut peer) = UnixStream::pair().unwrap();
    peer.set_read_timeout(Some(Duration::from_secs(3))).unwrap();
    let (looked_up, lookups) = mpsc::channel();
    let owners: UidResolver = Arc::new(move |protocol, local, _| {
        looked_up.send((protocol, local)).ok()?;
        Some(10123)
    });
    assert_eq!(
        start_tunnel(
            tun.as_fd(),
            1500,
            "",
            false,
            Arc::new(Allow),
            owners,
            None,
            "172.19.0.2"
        ),
        None
    );
    let runtime = &ENGINE.get().unwrap().runtime;
    runtime
        .handle()
        .block_on(runtime.engine().sample_usage_now())
        .unwrap();
    exchange(&mut peer);
    let lookup = lookups.recv_timeout(Duration::from_secs(3)).unwrap();
    assert_eq!(lookup, (17, "192.0.2.7:33811".parse().unwrap()));
    runtime
        .handle()
        .block_on(runtime.engine().sample_usage_now())
        .unwrap();
    let db = rusqlite::Connection::open(dir.path().join("state/honk.db")).unwrap();
    db.execute_batch("CREATE TRIGGER refuse_usage BEFORE INSERT ON traffic_usage_hourly BEGIN SELECT RAISE(ABORT, 'usage flush refused'); END").unwrap();
    drop(peer);
    let event: serde_json::Value = serde_json::from_str(&await_tunnel_failure(0).unwrap()).unwrap();
    assert_eq!(event["epoch"], 1);
    assert_eq!(event["code"], "eof");
    assert!(event["os_errno"].is_null());
    assert_eq!(stop_tunnel().unwrap(), "standby");
    // The refused flush is the failure the stop tells, before the closed tun.
    assert_eq!(tunnel_exit().as_deref(), Some("other"));
    // The stop dropped the lookup, and with it the sender.
    lookups.try_iter().for_each(drop);
    assert_eq!(
        lookups.recv_timeout(Duration::ZERO),
        Err(mpsc::RecvTimeoutError::Disconnected)
    );
}

#[test]
fn structured_exit_formats_code_and_errno_without_message_scraping() {
    assert_eq!(
        format_exit(TunnelExitCode::WriteError, Some(105)),
        "write_error os=105"
    );
    assert_eq!(format_exit(TunnelExitCode::Eof, None), "eof");
    assert_eq!(
        format_exit(TunnelExitCode::ReadError, Some(9)),
        "read_error os=9"
    );
    assert_eq!(
        format_exit(TunnelExitCode::EndpointClosed, None),
        "endpoint_closed"
    );
    assert_eq!(
        format_exit(TunnelExitCode::OwnerDropped, None),
        "owner_dropped"
    );
    assert_eq!(
        format_exit(TunnelExitCode::WorkerPanic, None),
        "worker_panic"
    );
    assert_eq!(
        format_exit(TunnelExitCode::WorkerError, None),
        "worker_error"
    );
}

#[test]
fn embed_options_uses_32_mib_budget() {
    let dir = TempDir::new("budget-32m");
    let embed = build_embed_options(Options {
        data_dir: dir.path().into(),
        crash_dir: dir.path().join("crash"),
        config: dir.path().join("initial.dae"),
        worker_threads: 2,
        hooks: Default::default(),
        network_resolver: None,
    });
    assert_eq!(embed.tun_memory_budget_bytes, 32 << 20);
}

#[test]
fn operation_reply_keeps_the_polling_floor() {
    let response = axum::response::Response::builder()
        .header(header::RETRY_AFTER, "3")
        .body(Body::from("running"))
        .unwrap();
    let mut cx = Context::from_waker(Waker::noop());
    let Poll::Ready(Ok(reply)) = std::pin::pin!(reply(response)).as_mut().poll(&mut cx) else {
        panic!("in-memory response did not complete");
    };
    assert_eq!(reply.retry_after_secs, 3);
    assert_eq!(reply.body, "running");
}

/// honk's event stream through the handles: it opens with `stream.ready`, whose id resumes it; a
/// close from another thread ends a waiting read; a cursor honk never gave is refused as expired.
fn streams_resume_and_close() {
    let handle = stream_open("/api/v1/events", None).unwrap();
    let StreamItem::Event(ready) = stream_next(handle) else {
        panic!("the stream did not open with stream.ready");
    };
    assert_eq!(ready.event, "stream.ready");
    let reading = std::thread::spawn(
        move || {
            while let StreamItem::Event(_) = stream_next(handle) {}
        },
    );
    std::thread::sleep(Duration::from_millis(200));
    stream_close(handle);
    reading.join().unwrap();
    assert!(matches!(stream_next(handle), StreamItem::End));

    let resumed = stream_open("/api/v1/events", ready.id.as_deref()).unwrap();
    let StreamItem::Event(again) = stream_next(resumed) else {
        panic!("the stream did not resume");
    };
    assert_eq!((again.event.as_str(), again.id), ("stream.ready", ready.id));
    stream_close(resumed);

    let expired = stream_open("/api/v1/events", Some("not-a-cursor")).unwrap();
    let StreamItem::Refused(reply) = stream_next(expired) else {
        panic!("an unknown cursor was accepted");
    };
    assert_eq!(reply.status, 409);
    assert!(reply.body.contains("event_cursor_expired"));
    assert!(matches!(stream_next(expired), StreamItem::End));
    stream_close(expired);
}
