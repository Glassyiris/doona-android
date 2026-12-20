//! At the Android MTU, applications starting together can all reach their TCP peer.

mod common;

use common::{Allow, TempDir, checksum_finish, checksum_words, open_seed};
use doonacore::engine;
use std::io::{Read, Write};
use std::net::{TcpListener, TcpStream};
use std::os::fd::AsFd;
use std::os::unix::net::UnixDatagram;
use std::sync::Arc;
use std::time::{Duration, Instant};

const REQUEST: &[u8] = b"GET / HTTP/1.0\r\nHost: 192.0.2.1\r\n\r\n";

fn send(peer: &UnixDatagram, src: u16, dst: u16, seq: u32, ack: u32, flags: u8, data: &[u8]) {
    let mut storage = [0; 44 + REQUEST.len()];
    let size = 44 + data.len();
    let p = &mut storage[..size];
    p[..20].copy_from_slice(&[
        0x45, 0, 0, size as u8, 0, 0, 0, 0, 64, 6, 0, 0, 192, 0, 2, 7, 192, 0, 2, 1,
    ]);
    p[20..22].copy_from_slice(&src.to_be_bytes());
    p[22..24].copy_from_slice(&dst.to_be_bytes());
    p[24..28].copy_from_slice(&seq.to_be_bytes());
    p[28..32].copy_from_slice(&ack.to_be_bytes());
    p[32..36].copy_from_slice(&[0x60, flags, 0xff, 0xff]);
    if flags == 2 {
        // Android advertises the TUN MTU minus the IPv4 and TCP headers.
        p[40..44].copy_from_slice(&[2, 4, 0xff, 0xd7]);
    }
    p[44..].copy_from_slice(data);
    let ip = checksum_finish(checksum_words(&p[..20]));
    let tcp = checksum_finish(checksum_words(&p[12..]) + 6 + (size - 20) as u32);
    p[10..12].copy_from_slice(&ip);
    p[36..38].copy_from_slice(&tcp);
    peer.send(p).unwrap();
}

fn greeting(peer: &UnixDatagram, src: u16, dst: u16) {
    send(peer, src, dst, 100, 0, 2, b"");
    let deadline = Instant::now() + Duration::from_secs(3);
    let mut pkt = [0; 1500];
    loop {
        assert!(Instant::now() < deadline, "no greeting for port {src}");
        let n = peer.recv(&mut pkt).unwrap();
        if n < 40 || pkt[22..24] != src.to_be_bytes() {
            continue;
        }
        assert_eq!(pkt[33] & 4, 0, "reset on port {src}");
        let seq = u32::from_be_bytes(pkt[24..28].try_into().unwrap());
        if pkt[33] & 2 != 0 {
            send(peer, src, dst, 101, seq.wrapping_add(1), 16, REQUEST);
        } else if let data @ [_, ..] = &pkt[20 + usize::from(pkt[32] >> 4) * 4..n] {
            assert_eq!(data, b"!");
            send(
                peer,
                src,
                dst,
                101 + REQUEST.len() as u32,
                seq.wrapping_add(1),
                16,
                b"",
            );
            return;
        }
    }
}

// Keep the application connections open together; probe connections are not application traffic.
fn serve_application(mut stream: TcpStream) -> Option<TcpStream> {
    stream
        .set_read_timeout(Some(Duration::from_secs(2)))
        .unwrap();
    let mut hello = [0; 3];
    stream.read_exact(&mut hello).ok()?;
    assert_eq!(hello, [5, 1, 0]);
    stream.write_all(&[5, 0]).ok()?;
    let mut header = [0; 4];
    stream.read_exact(&mut header).ok()?;
    let expected: &[u8] = match header {
        [5, 1, 0, 1] => &[192, 0, 2, 1, 0, 80],
        [5, 1, 0, 3] => b"\x09192.0.2.1\x00\x50",
        _ => return None,
    };
    let mut address = [0; 12];
    let address = &mut address[..expected.len()];
    stream.read_exact(address).ok()?;
    if address != expected {
        return None;
    }
    stream.write_all(&[5, 0, 0, 1, 127, 0, 0, 1, 0, 0]).unwrap();
    let mut message = [0; REQUEST.len()];
    stream.read_exact(&mut message).unwrap();
    assert_eq!(message, REQUEST);
    stream.write_all(b"!").unwrap();
    Some(stream)
}

#[test]
fn concurrent_connections_receive_their_first_byte() {
    let dir = TempDir::new("boot-capture");
    let listener = TcpListener::bind("127.0.0.1:0").unwrap();
    let proxy = listener.local_addr().unwrap();
    let data = dir.path().display();
    let seed = format!(
        r#"global {{
    nfqueue_enable: false
    dial_mode: domain
    data_dir: '{data}'
    preconnect_node_count: 0
    udp_warm_node_count: 0
    tcp_check_url: 'http://127.0.0.1/ping'
    udp_check_dns: '127.0.0.1:53'
    bootstrap_resolver: '127.0.0.1:53'
}}
node {{ peer: 'socks5://{proxy}' }}
group {{ auto {{
    filter: name('peer')
    policy: score
}} }}
routing {{ fallback: auto }}
"#
    );
    open_seed(dir.path(), &seed, None);
    let (tun, peer) = UnixDatagram::pair().unwrap();
    tun.set_nonblocking(true).unwrap();
    peer.set_read_timeout(Some(Duration::from_secs(3))).unwrap();
    assert_eq!(
        engine::start_tunnel(
            tun.as_fd(),
            65535,
            "",
            false,
            Arc::new(Allow),
            Arc::new(|_, _, _| None),
            None,
            "172.19.0.2",
        ),
        None
    );
    let clients = 64;
    let server = std::thread::spawn(move || {
        listener
            .incoming()
            .filter_map(|stream| serve_application(stream.unwrap()))
            .take(clients)
            .collect::<Vec<_>>()
    });
    for i in 0..clients {
        greeting(&peer, 20000 + i as u16, 80);
    }
    drop(server.join().unwrap());
    assert_eq!(engine::stop_tunnel().unwrap(), "standby");
}
