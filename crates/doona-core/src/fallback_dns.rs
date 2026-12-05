type Result<T> = std::result::Result<T, Box<dyn std::error::Error + Send + Sync>>;
use std::ffi::CString;
use std::net::{IpAddr, Ipv6Addr, SocketAddr, SocketAddrV6};

/// Kotlin sends comma-separated socket addresses; only the empty string clears the list.
pub(crate) fn servers(list: &str) -> Result<Vec<SocketAddr>> {
    if list.is_empty() {
        return Ok(Vec::new());
    }
    list.split(',')
        .filter_map(|item| address(item.trim()).transpose())
        .collect()
}

fn address(text: &str) -> Result<Option<SocketAddr>> {
    if let Ok(addr) = text.parse::<SocketAddr>() {
        return Ok(Some(addr));
    }
    if let Ok(ip) = text.parse::<IpAddr>() {
        return Ok(Some(SocketAddr::new(ip, 53)));
    }
    let (host, port) = match text.strip_prefix('[') {
        Some(bracketed) => {
            let (host, rest) = bracketed.split_once(']').ok_or("missing DNS bracket")?;
            let port = if rest.is_empty() {
                53
            } else {
                rest.strip_prefix(':').ok_or("invalid DNS port")?.parse()?
            };
            (host, port)
        }
        None => (text, 53),
    };
    scoped(host, port)
}

fn scoped(host: &str, port: u16) -> Result<Option<SocketAddr>> {
    let (ip, zone) = host.split_once('%').ok_or("invalid DNS address")?;
    let ip: Ipv6Addr = ip.parse()?;
    if zone.is_empty() {
        return Err("empty DNS scope".into());
    }
    let index = if zone.bytes().all(|b| b.is_ascii_digit()) {
        zone.parse()?
    } else {
        let name = CString::new(zone)?;
        // SAFETY: a NUL-terminated name; zero means the interface disappeared since the callback.
        let index = unsafe { libc::if_nametoindex(name.as_ptr()) };
        if index == 0 && ip.is_unicast_link_local() {
            return Ok(None);
        }
        if index == 0 {
            return Err("unknown DNS interface".into());
        }
        index
    };
    Ok(Some(SocketAddrV6::new(ip, port, 0, index).into()))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn numeric_and_interface_scopes_survive_normalization() {
        let addrs = servers("8.8.8.8:54,1.1.1.1,[2001:4860:4860::8888]:53,2001:db8::1,[fe80::1%3]:5353,fe80::1%lo,[fe80::2%w2-missing]:53").unwrap();
        // SAFETY: the loopback interface exists on Linux and Android.
        let lo = unsafe { libc::if_nametoindex(c"lo".as_ptr()) };
        assert_ne!(lo, 0);
        let expected: Vec<SocketAddr> = [
            "8.8.8.8:54",
            "1.1.1.1:53",
            "[2001:4860:4860::8888]:53",
            "[2001:db8::1]:53",
            "[fe80::1%3]:5353",
            &format!("[fe80::1%{lo}]:53"),
        ]
        .map(|s| s.parse().unwrap())
        .into();
        assert_eq!(addrs, expected);
        assert_eq!(
            servers("[fe80::1%lo]:53").unwrap(),
            [*expected.last().unwrap()]
        );
    }

    #[test]
    fn clearing_and_malformed_updates_are_distinct() {
        assert!(servers("").unwrap().is_empty());
        for invalid in [
            "garbage",
            "1.1.1.1:53,",
            "[fe80::1%]:53",
            "[fe80::1%lo]:bad",
        ] {
            assert!(servers(invalid).is_err());
        }
    }
}
