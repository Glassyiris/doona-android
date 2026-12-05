use crate::bridge::{Bridge, Host};
use crate::bridge_tests::{get, isolated, seed};
use crate::testutil::TempDir;
use honk_outbound::util::{SocketProtector, connect_marked_addr};
use std::io::{self, Read, Write};
use std::net::{Ipv4Addr, TcpListener, UdpSocket};
use std::os::{
    fd::{AsFd, RawFd},
    unix::net::UnixStream,
};
use std::process::Command;
use std::sync::{
    Arc,
    atomic::{AtomicUsize, Ordering},
};
use std::time::{Duration, Instant};

struct Policy {
    allow: bool,
    calls: AtomicUsize,
}
impl Policy {
    fn new(allow: bool) -> Arc<Self> {
        Arc::new(Self {
            allow,
            calls: AtomicUsize::new(0),
        })
    }
}
impl SocketProtector for Policy {
    fn protect(&self, _: RawFd) -> io::Result<()> {
        self.calls.fetch_add(1, Ordering::Relaxed);
        if self.allow {
            Ok(())
        } else {
            Err(io::ErrorKind::PermissionDenied.into())
        }
    }
}

fn running(core: &Bridge, policy: Arc<Policy>) -> UnixStream {
    let (original, peer) = UnixStream::pair().unwrap();
    core.start(original.as_fd(), 1500, vec![], policy).unwrap();
    drop(original); // Only honk's duplicate can carry subsequent traffic.
    peer.set_read_timeout(Some(Duration::from_secs(3))).unwrap();
    peer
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

fn usage(core: &Bridge) -> u64 {
    get(core, "/api/v1/x-honk/runtime/usage?granularity=hour")["buckets"]
        .as_array()
        .unwrap()
        .iter()
        .map(|r| r["upload_bytes"].as_str().unwrap().parse::<u64>().unwrap())
        .sum()
}

#[test]
fn cloned_fd_drives_traffic_and_usage_is_opt_in() {
    isolated(|| {
        let dir = TempDir::new("sampling");
        let host = Host::default();
        let core = host.open(|| Ok(seed(dir.path()))).unwrap();
        let mut peer = running(core, Policy::new(true));
        exchange(&mut peer);
        core.sample(true).unwrap();
        let before = usage(core);
        exchange(&mut peer);
        core.sample(false).unwrap();
        let runtime = get(core, "/api/v1/runtime");
        let rate = &runtime["traffic"]["rates"]["upload_bytes_per_second"];
        assert!(
            rate.as_str().unwrap().parse::<u64>().unwrap() > 0,
            "{runtime}"
        );
        assert_eq!(usage(core), before);
        core.sample(true).unwrap();
        assert!(usage(core) >= before + 4);
        core.stop().unwrap();
        assert_eq!(peer.read(&mut [0]).unwrap(), 0);
    });
}

#[test]
fn refusing_protector_prevents_physical_connect() {
    isolated(|| {
        let dir = TempDir::new("protect");
        let host = Host::default();
        let core = host.open(|| Ok(seed(dir.path()))).unwrap();
        // honk exempts loopback; use a real, non-loopback address of this guest, never a remote host.
        let ips = Command::new("hostname").arg("-I").output().unwrap();
        let ip = std::str::from_utf8(&ips.stdout)
            .unwrap()
            .split_whitespace()
            .filter_map(|s| s.parse::<Ipv4Addr>().ok())
            .find(|ip| !ip.is_loopback())
            .unwrap();
        let local = TcpListener::bind((ip, 0)).unwrap();
        local.set_nonblocking(true).unwrap();
        let policy = Policy::new(false);
        let _peer = running(core, policy.clone());
        let dial = || {
            core.runtime.handle().block_on(connect_marked_addr(
                local.local_addr().unwrap(),
                None,
                Duration::from_secs(1),
            ))
        };
        assert!(dial().is_err(), "a refused socket connected");
        assert!(policy.calls.load(Ordering::Relaxed) > 0);
        assert_eq!(
            local.accept().unwrap_err().kind(),
            io::ErrorKind::WouldBlock
        );
        core.stop().unwrap();
        let _peer = running(core, Policy::new(true));
        let _connected = dial().unwrap();
        assert_eq!(local.accept().unwrap().1.ip(), ip);
        core.stop().unwrap();
    });
}

fn released(policy: &std::sync::Weak<Policy>) {
    let end = Instant::now() + Duration::from_secs(3);
    while policy.strong_count() != 0 {
        assert!(Instant::now() < end, "failed epoch retained its protector");
        std::thread::yield_now();
    }
}

#[test]
fn waiters_observe_idle_and_late_failure_without_lifecycle_lock() {
    isolated(|| {
        let dir = TempDir::new("failure");
        let host = Host::default();
        let core = host.open(|| Ok(seed(dir.path()))).unwrap();
        let _peer = running(core, Policy::new(true));
        std::thread::scope(|scope| {
            let waiter = scope.spawn(|| core.await_failure(0).unwrap());
            core.stop().unwrap();
            assert_eq!(waiter.join().unwrap(), "");
        });
        let policy = Policy::new(true);
        let weak = Arc::downgrade(&policy);
        let peer = running(core, policy);
        drop(peer);
        // No waiter needed for either resource to be released. The error survives late subscription.
        released(&weak);
        let failure: serde_json::Value =
            serde_json::from_str(&core.await_failure(1).unwrap()).unwrap();
        assert_eq!(
            failure,
            serde_json::json!({"epoch":2,"reason":"tunnel I/O failed"})
        );
        std::thread::scope(|scope| {
            let waiter = scope.spawn(|| core.await_failure(2).unwrap());
            core.stop()
                .expect("a reclaimed failed epoch must not trigger the host kill deadline");
            assert_eq!(waiter.join().unwrap(), "");
        });
    });
}

#[test]
fn failed_epoch_does_not_hide_usage_flush_failure() {
    isolated(|| {
        let dir = TempDir::new("flush-failure");
        let host = Host::default();
        let core = host.open(|| Ok(seed(dir.path()))).unwrap();
        let mut peer = running(core, Policy::new(true));
        core.sample(true).unwrap();
        exchange(&mut peer);
        core.sample(true).unwrap();
        let trigger = Command::new("sqlite3")
            .arg(dir.path().join("state/honk.db"))
            .arg("CREATE TRIGGER refuse_usage BEFORE INSERT ON traffic_usage_hourly BEGIN SELECT RAISE(ABORT, 'usage flush refused'); END;")
            .output()
            .unwrap();
        assert!(trigger.status.success(), "{:?}", trigger.stderr);
        drop(peer);
        assert!(!core.await_failure(0).unwrap().is_empty());
        let error = core.stop().unwrap_err();
        // SQLite reports SQLITE_CONSTRAINT_TRIGGER without disclosing its message.
        assert!(
            error.to_string().contains("SQLite result code 1811"),
            "{error}"
        );
    });
}

#[cfg(feature = "fault-hook")]
#[test]
fn injected_fault_stops_and_is_cleared_by_explicit_stop() {
    isolated(|| {
        let dir = TempDir::new("fault");
        let host = Host::default();
        let core = host.open(|| Ok(seed(dir.path()))).unwrap();
        let mut peer = running(core, Policy::new(true));
        std::thread::scope(|scope| {
            let waiter = scope.spawn(|| core.await_failure(0).unwrap());
            core.debug_fault().unwrap();
            let value: serde_json::Value = serde_json::from_str(&waiter.join().unwrap()).unwrap();
            assert_eq!(value, serde_json::json!({"epoch":1,"reason":"debugFault"}));
        });
        assert_eq!(peer.read(&mut [0]).unwrap(), 0);
        assert!(!core.await_failure(0).unwrap().is_empty());
        core.stop().unwrap();
        assert_eq!(core.await_failure(0).unwrap(), "");
    });
}
