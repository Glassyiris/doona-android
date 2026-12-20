use super::{http_origins, valid_geo_asset_path};
use crate::testutil::TempDir;

fn pb_varint(out: &mut Vec<u8>, mut value: u64) {
    loop {
        let mut byte = (value & 0x7f) as u8;
        value >>= 7;
        if value != 0 {
            byte |= 0x80;
        }
        out.push(byte);
        if value == 0 {
            break;
        }
    }
}

fn pb_bytes(out: &mut Vec<u8>, field: u32, data: &[u8]) {
    pb_varint(out, u64::from((field << 3) | 2));
    pb_varint(out, data.len() as u64);
    out.extend_from_slice(data);
}

fn minimal_geosite_dat(code: &str, domain: &str) -> Vec<u8> {
    let mut dom = Vec::new();
    pb_varint(&mut dom, 1 << 3); // field 1, wire type 0 (varint)
    pb_varint(&mut dom, 2); // Domain::Type::RootDomain
    pb_bytes(&mut dom, 2, domain.as_bytes());
    let mut entry = Vec::new();
    pb_bytes(&mut entry, 1, code.as_bytes());
    pb_bytes(&mut entry, 2, &dom);
    let mut list = Vec::new();
    pb_bytes(&mut list, 1, &entry);
    list
}

#[test]
fn valid_geo_asset_path_accepts_custom_minimal_geosite_and_rejects_corrupt() {
    let dir = TempDir::new("custom-geosite");
    let path = dir.path().join("geosite.dat");
    let valid = minimal_geosite_dat("my-custom", "example.com");
    std::fs::write(&path, &valid).unwrap();
    // Must not initialize or mutate honk_config::paths::DATA_DIR (verified by concurrent
    // engine::tests::failed_usage_flush_keeps_a_stopped_tunnel calling set_data_dir in this binary).
    assert!(valid_geo_asset_path(&path));

    let mut corrupt = valid;
    for byte in corrupt.iter_mut().take(8) {
        *byte = 0xff;
    }
    std::fs::write(&path, &corrupt).unwrap();
    assert!(!valid_geo_asset_path(&path));
    assert!(!valid_geo_asset_path(&dir.path().join("other.dat")));
}

#[test]
fn an_unquoted_probe_with_a_brace_does_not_hide_a_public_subscription() {
    let text = "global { tcp_check_url: http://probe.example/{path }\n\
                subscription { feed: 'http://feed.example/sub' }";
    assert_eq!(http_origins(text), ["http://feed.example"]);
}

#[test]
fn a_malformed_subscription_url_has_no_http_origin() {
    let text =
        "subscription {\n  broken: 'http://[invalid/sub'\n  feed: 'http://feed.example/sub'\n}";
    assert_eq!(http_origins(text), ["http://feed.example"]);
}
