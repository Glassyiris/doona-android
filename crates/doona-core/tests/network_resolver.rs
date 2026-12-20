//! `NetworkResolver` wiring on BOTH `EmbedOptions` (Standby) and `TunnelConfig` (Running),
//! failing closed without falling back to system resolvers.

mod common;

use common::{Allow, TempDir, open_seed};
use doonacore::engine;
use honk_core::embed::NetworkResolver;
use serde_json::json;
use std::io;
use std::os::fd::AsFd;
use std::os::unix::net::UnixDatagram;
use std::sync::Arc;
use std::sync::atomic::{AtomicUsize, Ordering};

fn failing_resolver(counter: Arc<AtomicUsize>) -> NetworkResolver {
    Arc::new(move |_host: &str| {
        counter.fetch_add(1, Ordering::Relaxed);
        Err(io::Error::new(
            io::ErrorKind::NotFound,
            "fail closed host resolver",
        ))
    })
}

fn probe_node(node_id: &str) {
    let (status, accepted) = common::call(
        "POST",
        "/api/v1/probes",
        Some(json!({
            "target": { "type": "node", "node_id": node_id },
            "kind": "http",
            "transport": ["tcp"],
            "ip_version": "any",
            "warmth": "cold",
            "attempt_timeout_ms": 1000
        })),
        &[],
    );
    assert_eq!(status, 202, "{accepted}");
    let _ = common::finished(&accepted);
}

fn seed_config(dir: &TempDir) -> String {
    let data = dir.path().display();
    format!(
        r#"global {{
    nfqueue_enable: false
    dial_mode: ip
    data_dir: '{data}'
    preconnect_node_count: 0
    udp_warm_node_count: 0
    tcp_check_url: 'http://127.0.0.1/ping'
    udp_check_dns: '127.0.0.1:53'
}}
node {{
    standby_peer: 'socks5://standby.invalid:1080'
    running_peer: 'socks5://running.invalid:1080'
}}
routing {{ fallback: direct }}
"#
    )
}

fn node_id(nodes: &serde_json::Value, name: &str) -> String {
    nodes["nodes"]
        .as_array()
        .unwrap()
        .iter()
        .find(|n| n["name"] == name)
        .unwrap()["id"]
        .as_str()
        .unwrap()
        .to_owned()
}

#[test]
fn network_resolver_runs_in_standby_and_tunnel_override_fails_closed() {
    let dir = TempDir::new("network-resolver");
    let engine_calls = Arc::new(AtomicUsize::new(0));
    open_seed(
        dir.path(),
        &seed_config(&dir),
        Some(failing_resolver(Arc::clone(&engine_calls))),
    );

    let nodes = common::ok("GET", "/api/v1/nodes", None);
    let standby_id = node_id(&nodes, "standby_peer");
    let running_id = node_id(&nodes, "running_peer");

    // Standby lookup must hit EmbedOptions.network_resolver.
    probe_node(&standby_id);
    let standby_count = engine_calls.load(Ordering::Relaxed);
    assert!(standby_count >= 1, "expected standby resolver calls");

    // Running tunnel installs a distinct TunnelConfig.network_resolver override.
    let tunnel_calls = Arc::new(AtomicUsize::new(0));
    let (tun, _peer) = UnixDatagram::pair().unwrap();
    tun.set_nonblocking(true).unwrap();
    assert_eq!(
        engine::start_tunnel(
            tun.as_fd(),
            1500,
            "",
            false,
            Arc::new(Allow),
            Arc::new(|_, _, _| None),
            Some(failing_resolver(Arc::clone(&tunnel_calls))),
            "172.19.0.2",
        ),
        None
    );

    probe_node(&running_id);
    assert!(tunnel_calls.load(Ordering::Relaxed) >= 1);
    assert_eq!(engine_calls.load(Ordering::Relaxed), standby_count);
    assert_eq!(engine::stop_tunnel().unwrap(), "standby");
}
