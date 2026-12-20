//! `AppDirect` UDP/53 + TCP/53 virtual TUN DNS wire forwarding (`172.19.0.2:53` -> `fallback_dns`
//! over `SocketPurpose::AppDirect`), including RRTYPE `HTTPS` (65), applied via hot
//! `replace_app_routing_policy` strictly before `start_tunnel`.

mod common;

use common::{TempDir, checksum_finish, checksum_words, ip_checksum, ipv4_udp, open_seed};
use doonacore::engine;
use honk_core::embed::SocketPurpose;
use honk_outbound::util::SocketProtector;
use std::io::{self, Read, Write};
use std::net::{TcpListener, UdpSocket};
use std::os::fd::{AsFd, RawFd};
use std::os::unix::net::UnixDatagram;
use std::sync::Arc;
use std::sync::atomic::{AtomicUsize, Ordering};
use std::time::{Duration, Instant};

const APP_UID: u32 = 10_123;
const VIRTUAL_DNS_IP: [u8; 4] = [172, 19, 0, 2];

struct RecordingProtector {
    app_direct_calls: Arc<AtomicUsize>,
}

impl SocketProtector for RecordingProtector {
    fn protect(&self, _: RawFd) -> io::Result<()> {
        Ok(())
    }

    fn protect_for(&self, _: RawFd, purpose: SocketPurpose) -> io::Result<()> {
        if purpose == SocketPurpose::AppDirect {
            self.app_direct_calls.fetch_add(1, Ordering::Relaxed);
        }
        Ok(())
    }
}

/// DNS query for `svcb.example` RRTYPE HTTPS (65), class IN (1).
fn https_query(txid: [u8; 2]) -> Vec<u8> {
    let mut msg = vec![
        txid[0], txid[1], 0x01, 0x00, 0x00, 0x01, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00,
    ];
    msg.extend_from_slice(b"\x04svcb\x07example\x00\x00\x41\x00\x01");
    msg
}

/// Echoes the DNS question with QR=1, NOERROR, and one HTTPS (65) RR answer.
fn dns_reply(query: &[u8]) -> Vec<u8> {
    let mut reply = query.to_vec();
    reply[2] = 0x81;
    reply[3] = 0x80;
    reply[6] = 0x00;
    reply[7] = 0x01;
    // Compression pointer to question name at offset 12, TYPE=65, CLASS=1, TTL=60, RDLENGTH=3.
    reply.extend_from_slice(&[
        0xc0, 0x0c, 0x00, 0x41, 0x00, 0x01, 0, 0, 0, 60, 0, 3, 0, 1, 0,
    ]);
    reply
}

fn ipv4_tcp(src_port: u16, dst_port: u16, seq: u32, ack: u32, flags: u8, data: &[u8]) -> Vec<u8> {
    let total = 40 + data.len();
    let mut pkt = vec![
        0x45,
        0,
        (total >> 8) as u8,
        total as u8,
        0,
        0,
        0,
        0,
        64,
        6,
        0,
        0,
        192,
        0,
        2,
        7,
        VIRTUAL_DNS_IP[0],
        VIRTUAL_DNS_IP[1],
        VIRTUAL_DNS_IP[2],
        VIRTUAL_DNS_IP[3],
    ];
    pkt.extend_from_slice(&src_port.to_be_bytes());
    pkt.extend_from_slice(&dst_port.to_be_bytes());
    pkt.extend_from_slice(&seq.to_be_bytes());
    pkt.extend_from_slice(&ack.to_be_bytes());
    pkt.extend_from_slice(&[0x50, flags, 0xff, 0xff, 0, 0, 0, 0]);
    pkt.extend_from_slice(data);
    let ip = ip_checksum(&pkt[..20]);
    pkt[10..12].copy_from_slice(&ip);
    let tcp = checksum_finish(checksum_words(&pkt[12..]) + 6 + (total - 20) as u32);
    pkt[36..38].copy_from_slice(&tcp);
    pkt
}

fn local_non_loopback_ipv4() -> Option<std::net::Ipv4Addr> {
    let probe = UdpSocket::bind("0.0.0.0:0").ok()?;
    probe.connect("192.0.2.1:53").ok()?;
    match probe.local_addr().ok()?.ip() {
        std::net::IpAddr::V4(ip) if !ip.is_loopback() && !ip.is_unspecified() => Some(ip),
        _ => None,
    }
}

fn spawn_dns_servers() -> (
    std::net::SocketAddr,
    bool,
    std::thread::JoinHandle<()>,
    std::thread::JoinHandle<()>,
) {
    // Loopback peers intentionally skip SocketProtector; bind a local non-loopback IP when available.
    let ip = local_non_loopback_ipv4().unwrap_or(std::net::Ipv4Addr::LOCALHOST);
    let (tcp, udp) = (0..32)
        .find_map(|_| {
            let tcp = TcpListener::bind((ip, 0)).ok()?;
            let udp = UdpSocket::bind(tcp.local_addr().ok()?).ok()?;
            Some((tcp, udp))
        })
        .expect("failed to bind paired UDP+TCP mock fallback DNS server");
    let addr = tcp.local_addr().unwrap();
    udp.set_read_timeout(Some(Duration::from_secs(5))).unwrap();
    let udp_thread = std::thread::spawn(move || {
        let mut buf = [0u8; 512];
        if let Ok((n, peer)) = udp.recv_from(&mut buf) {
            let _ = udp.send_to(&dns_reply(&buf[..n]), peer);
        }
    });
    let tcp_thread = std::thread::spawn(move || {
        if let Ok((mut stream, _)) = tcp.accept() {
            stream
                .set_read_timeout(Some(Duration::from_secs(5)))
                .unwrap();
            let mut len = [0u8; 2];
            if stream.read_exact(&mut len).is_ok() {
                let mut query = vec![0u8; u16::from_be_bytes(len) as usize];
                if stream.read_exact(&mut query).is_ok() {
                    let reply = dns_reply(&query);
                    let mut framed = (reply.len() as u16).to_be_bytes().to_vec();
                    framed.extend_from_slice(&reply);
                    let _ = stream.write_all(&framed);
                }
            }
        }
    });
    (addr, !ip.is_loopback(), udp_thread, tcp_thread)
}

fn assert_tcp_dns_reply(peer: &UnixDatagram, src_port: u16, txid: [u8; 2]) {
    let query = https_query(txid);
    let mut framed = (query.len() as u16).to_be_bytes().to_vec();
    framed.extend_from_slice(&query);
    peer.send(&ipv4_tcp(src_port, 53, 100, 0, 2, &[])).unwrap();
    let deadline = Instant::now() + Duration::from_secs(5);
    let mut pkt = [0u8; 1500];
    let mut received = Vec::new();
    while Instant::now() < deadline {
        let n = peer.recv(&mut pkt).unwrap();
        if n < 40 || pkt[9] != 6 || pkt[22..24] != src_port.to_be_bytes() {
            continue;
        }
        assert_eq!(pkt[33] & 4, 0, "unexpected TCP RST on virtual DNS");
        let seq = u32::from_be_bytes(pkt[24..28].try_into().unwrap());
        let hdr = 20 + usize::from(pkt[32] >> 4) * 4;
        if pkt[33] & 2 != 0 {
            peer.send(&ipv4_tcp(
                src_port,
                53,
                101,
                seq.wrapping_add(1),
                16,
                &framed,
            ))
            .unwrap();
        } else if hdr < n {
            received.extend_from_slice(&pkt[hdr..n]);
            if received.len() >= 2 {
                let want = u16::from_be_bytes([received[0], received[1]]) as usize;
                if received.len() >= 2 + want {
                    let ans = &received[2..2 + want];
                    assert_eq!(&ans[..2], &txid);
                    assert_eq!(ans[2] & 0x80, 0x80, "QR response bit");
                    assert_eq!(ans[3] & 0x0f, 0, "NOERROR");
                    assert_eq!(&ans[6..8], &[0, 1], "1 HTTPS answer");
                    return;
                }
            }
        }
    }
    panic!("timed out waiting for AppDirect TCP/53 virtual DNS reply");
}

fn seed_config(dir: &TempDir) -> String {
    format!(
        r#"global {{
    nfqueue_enable: false
    dial_mode: ip
    data_dir: '{}'
    tcp_check_url: 'http://127.0.0.1/ping'
    udp_check_dns: '127.0.0.1:53'
}}
dns {{
    upstream {{ dead: 'udp://127.0.0.1:1' }}
    routing {{ request {{ fallback: dead }} }}
}}
routing {{ fallback: block }}
"#,
        dir.path().display()
    )
}

#[test]
fn app_direct_udp_and_tcp_virtual_dns_wire_forward_to_fallback_dns() {
    let dir = TempDir::new("app-direct-vdns");
    let (dns_addr, expect_protect, udp_srv, tcp_srv) = spawn_dns_servers();
    open_seed(dir.path(), &seed_config(&dir), None);

    // Apply hot per-app policy strictly BEFORE start_tunnel (mode 1 = BypassListed).
    let generation = engine::replace_app_routing_policy(1, &[APP_UID], false).unwrap();
    assert!(generation >= 1);

    let app_direct_calls = Arc::new(AtomicUsize::new(0));
    let (tun, peer) = UnixDatagram::pair().unwrap();
    tun.set_nonblocking(true).unwrap();
    peer.set_read_timeout(Some(Duration::from_secs(5))).unwrap();
    assert_eq!(
        engine::start_tunnel(
            tun.as_fd(),
            1500,
            &dns_addr.to_string(),
            false,
            Arc::new(RecordingProtector {
                app_direct_calls: Arc::clone(&app_direct_calls),
            }),
            Arc::new(|_, _, _| Some(APP_UID)),
            None,
            "172.19.0.2",
        ),
        None
    );

    // 1. UDP/53 HTTPS (65) query to virtual DNS IP 172.19.0.2:53.
    let udp_query = https_query([0xab, 0xcd]);
    peer.send(&ipv4_udp(41001, VIRTUAL_DNS_IP, 53, &udp_query))
        .unwrap();
    let mut buf = [0u8; 1500];
    let n = peer.recv(&mut buf).unwrap();
    assert_eq!(&buf[12..16], &VIRTUAL_DNS_IP);
    let udp_ans = &buf[28..n];
    assert_eq!(&udp_ans[..2], &[0xab, 0xcd]);
    assert_eq!(udp_ans[2] & 0x80, 0x80, "QR response bit");
    assert_eq!(udp_ans[3] & 0x0f, 0, "NOERROR");
    assert_eq!(&udp_ans[6..8], &[0, 1], "1 HTTPS answer");

    // 2. TCP/53 HTTPS (65) query to virtual DNS IP 172.19.0.2:53.
    assert_tcp_dns_reply(&peer, 41002, [0xef, 0x01]);

    if expect_protect {
        assert!(
            app_direct_calls.load(Ordering::Relaxed) >= 2,
            "expected SocketPurpose::AppDirect on both UDP/53 and TCP/53"
        );
    }
    assert_eq!(engine::stop_tunnel().unwrap(), "standby");
    udp_srv.join().unwrap();
    tcp_srv.join().unwrap();
}
