//! The JNI surface of `dev.doona.android.vpn.NativeCore`: the instance methods of a Kotlin
//! `object`, so the second argument is that object, which is ignored. Each export only converts
//! arguments and delegates to [`engine`].
//!
//! `native_method!` wraps every body in `catch_unwind`; [`ThrowInternal`] turns an escaped panic
//! or JNI failure into `IllegalStateException("internal")`, a fixed message that never carries
//! the payload. The macro's ABI check in jni-macros 0.22.4 expands to `AtomicBool::fetch_update`,
//! deprecated since Rust 1.99, hence `allow(deprecated)` on each declaration
//! (<https://github.com/jni-rs/jni-rs/issues/846>). The exports are bound by name, so a parameter
//! or result typed `JObject` here is the Kotlin type the declaration names (`SocketProtector`,
//! `ConnectionOwners`, `HostResolver`, `NativeResponse`, `Map`; `streamNext`'s `StreamItem`).

use crate::bridge;
use crate::engine::{self, Options, Reply, StreamItem};
use honk_core::embed::NetworkResolver;
use jni::errors::{ErrorPolicy, Result};
use jni::objects::{IntoAuto as _, JIntArray, JMap, JObject, JString, JValue};
use jni::sys::{jboolean, jint, jlong};
use jni::{Env, NativeMethod, jni_sig, jni_str, native_method};
use std::os::fd::BorrowedFd;
use std::path::{Path, PathBuf};
use std::sync::Once;

fn throw_internal(env: &mut Env<'_>) {
    if env.exception_check() {
        return;
    }
    // Err(JavaException) is the thrown exception itself; nothing else may follow it.
    let _ = env.throw_new(
        jni_str!("java/lang/IllegalStateException"),
        jni_str!("internal"),
    );
}

/// Drops a panic payload; its destructor may panic too, and that second payload is leaked.
fn discard_panic_payload(payload: Box<dyn std::any::Any + Send>) {
    let second = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| drop(payload)));
    if let Err(payload) = second {
        let _leaked = std::mem::ManuallyDrop::new(payload);
    }
}

/// Throws `IllegalStateException("internal")` unless an exception is already pending.
pub struct ThrowInternal;

impl<T: Default, E: std::error::Error> ErrorPolicy<T, E> for ThrowInternal {
    type Captures<'unowned_env_local: 'native_method, 'native_method> = ();

    fn on_error<'unowned_env_local: 'native_method, 'native_method>(
        env: &mut Env<'unowned_env_local>,
        _captures: &mut Self::Captures<'unowned_env_local, 'native_method>,
        _err: E,
    ) -> Result<T> {
        log::error!("jni call failed");
        throw_internal(env);
        Ok(T::default())
    }

    fn on_panic<'unowned_env_local: 'native_method, 'native_method>(
        env: &mut Env<'unowned_env_local>,
        _captures: &mut Self::Captures<'unowned_env_local, 'native_method>,
        payload: Box<dyn std::any::Any + Send + 'static>,
    ) -> Result<T> {
        discard_panic_payload(payload);
        throw_internal(env);
        Ok(T::default())
    }
}

/// Replaces the default hook, which prints the payload, with one that does nothing: the payload
/// may quote an address or a URL, and a hook that logged would wait forever on a logger that
/// panicked while it held its lock. Once, before `open` installs the crash hook over it
/// (`panics.rs`), which a second call would drop.
fn install_panic_hook() {
    static ONCE: Once = Once::new();
    ONCE.call_once(|| std::panic::set_hook(Box::new(|_| {})));
}

/// A new string, or Java `null` for none.
fn null_or<'local>(env: &mut Env<'local>, text: Option<String>) -> Result<JString<'local>> {
    match text {
        Some(text) => env.new_string(text),
        None => Ok(JString::null()),
    }
}

fn optional_string(env: &mut Env<'_>, text: &JString<'_>) -> Result<Option<String>> {
    if text.is_null() {
        Ok(None)
    } else {
        Ok(Some(text.try_to_string(env)?))
    }
}

fn optional_resolver(env: &mut Env<'_>, resolver: &JObject<'_>) -> Result<Option<NetworkResolver>> {
    if resolver.is_null() {
        Ok(None)
    } else {
        Ok(Some(bridge::network_resolver(env, resolver)?))
    }
}

/// Pure file-level geo asset validation without mutating global `data_dir` or constructing a `Router`.
pub(crate) fn valid_geo_asset_path(path: &Path) -> bool {
    let Some(name) = path.file_name().and_then(|name| name.to_str()) else {
        return false;
    };
    let is_geosite = match name {
        "geosite.dat" => true,
        "geoip.dat" => false,
        _ => return false,
    };
    honk_core::routing::validate_geo_file(path, is_geosite).is_ok()
}

#[allow(deprecated)]
const _: NativeMethod = native_method! {
    java_type = "dev.doona.android.vpn.NativeCore",
    fn valid_geo_asset(path: JString) -> jboolean,
    export = "Java_dev_doona_android_vpn_NativeCore_validGeoAsset",
    error_policy = ThrowInternal,
};

fn valid_geo_asset(env: &mut Env, _this: JObject, path: JString) -> Result<jboolean> {
    let path = PathBuf::from(path.try_to_string(env)?);
    Ok(valid_geo_asset_path(&path))
}

#[allow(deprecated)]
const _: NativeMethod = native_method! {
    java_type = "dev.doona.android.vpn.NativeCore",
    fn open(data_dir: JString, crash_dir: JString, config_path: JString, worker_threads: jint, resolver: JObject) -> JString,
    export = "Java_dev_doona_android_vpn_NativeCore_open",
    error_policy = ThrowInternal,
};

fn open<'local>(
    env: &mut Env<'local>,
    _this: JObject<'local>,
    data_dir: JString<'local>,
    crash_dir: JString<'local>,
    config_path: JString<'local>,
    worker_threads: jint,
    resolver: JObject<'local>,
) -> Result<JString<'local>> {
    let network_resolver = optional_resolver(env, &resolver)?;
    let options = Options {
        data_dir: PathBuf::from(data_dir.try_to_string(env)?),
        crash_dir: PathBuf::from(crash_dir.try_to_string(env)?),
        config: PathBuf::from(config_path.try_to_string(env)?),
        worker_threads: usize::try_from(worker_threads).unwrap_or(0),
        hooks: bridge::attach_hooks(env.get_java_vm()?),
        network_resolver,
    };
    // Before honk's threads exist, so the crash hook sees every panic.
    install_panic_hook();
    let failed = engine::open(options);
    null_or(env, failed)
}

#[allow(deprecated)]
const _: NativeMethod = native_method! {
    java_type = "dev.doona.android.vpn.NativeCore",
    fn state() -> JString,
    export = "Java_dev_doona_android_vpn_NativeCore_state",
    error_policy = ThrowInternal,
};

fn state<'local>(env: &mut Env<'local>, _this: JObject<'local>) -> Result<JString<'local>> {
    env.new_string(engine::state())
}

#[allow(deprecated)]
const _: NativeMethod = native_method! {
    java_type = "dev.doona.android.vpn.NativeCore",
    fn start_tunnel(tun_fd: jint, mtu: jint, dns: JString, ipv6_off: jboolean, protector: JObject, owners: JObject, resolver: JObject, virtual_dns_ips: JString) -> JString,
    export = "Java_dev_doona_android_vpn_NativeCore_startTunnel",
    error_policy = ThrowInternal,
};

#[allow(clippy::too_many_arguments)] // NativeCore.startTunnel's own parameters.
fn start_tunnel<'local>(
    env: &mut Env<'local>,
    _this: JObject<'local>,
    tun_fd: jint,
    mtu: jint,
    dns: JString<'local>,
    ipv6_off: jboolean,
    protector: JObject<'local>,
    owners: JObject<'local>,
    resolver: JObject<'local>,
    virtual_dns_ips: JString<'local>,
) -> Result<JString<'local>> {
    let dns = dns.try_to_string(env)?;
    let protector = bridge::protector(env, &protector)?;
    let owners = bridge::owners(env, &owners)?;
    let network_resolver = optional_resolver(env, &resolver)?;
    let virtual_dns_ips = optional_string(env, &virtual_dns_ips)?.unwrap_or_default();
    let failed = if tun_fd < 0 {
        Some(engine::internal("no tun descriptor"))
    } else {
        // SAFETY: the caller keeps `tun_fd` open for this call; honk gets its own duplicate.
        let tun = unsafe { BorrowedFd::borrow_raw(tun_fd) };
        engine::start_tunnel(
            tun,
            mtu,
            &dns,
            ipv6_off,
            protector,
            owners,
            network_resolver,
            &virtual_dns_ips,
        )
    };
    null_or(env, failed)
}

#[allow(deprecated)]
const _: NativeMethod = native_method! {
    java_type = "dev.doona.android.vpn.NativeCore",
    fn replace_app_routing_policy(mode: jint, uids: jint[], unknown_direct: jboolean) -> jlong,
    export = "Java_dev_doona_android_vpn_NativeCore_replaceAppRoutingPolicy",
    error_policy = ThrowInternal,
};

fn replace_app_routing_policy<'local>(
    env: &mut Env<'local>,
    _this: JObject<'local>,
    mode: jint,
    uids: JIntArray<'local>,
    unknown_direct: jboolean,
) -> Result<jlong> {
    let parsed = if uids.is_null() {
        Vec::new()
    } else {
        let mut raw = vec![0 as jint; uids.len(env)?];
        if !raw.is_empty() {
            uids.get_region(env, 0, &mut raw)?;
        }
        raw.into_iter()
            .filter_map(|uid| u32::try_from(uid).ok())
            .collect()
    };
    match engine::replace_app_routing_policy(mode, &parsed, unknown_direct) {
        Ok(generation) => Ok(generation as jlong),
        Err(_) => {
            throw_internal(env);
            Ok(0)
        }
    }
}

#[allow(deprecated)]
const _: NativeMethod = native_method! {
    java_type = "dev.doona.android.vpn.NativeCore",
    fn stop_tunnel() -> JString,
    export = "Java_dev_doona_android_vpn_NativeCore_stopTunnel",
    error_policy = ThrowInternal,
};

fn stop_tunnel<'local>(env: &mut Env<'local>, _this: JObject<'local>) -> Result<JString<'local>> {
    match engine::stop_tunnel() {
        Ok(state) => env.new_string(state),
        Err(_) => {
            throw_internal(env);
            Ok(JString::null())
        }
    }
}

#[allow(deprecated)]
const _: NativeMethod = native_method! {
    java_type = "dev.doona.android.vpn.NativeCore",
    fn tunnel_exit() -> JString,
    export = "Java_dev_doona_android_vpn_NativeCore_tunnelExit",
    error_policy = ThrowInternal,
};

fn tunnel_exit<'local>(env: &mut Env<'local>, _this: JObject<'local>) -> Result<JString<'local>> {
    null_or(env, engine::tunnel_exit())
}

#[allow(deprecated)]
const _: NativeMethod = native_method! {
    java_type = "dev.doona.android.vpn.NativeCore",
    fn sample_traffic(usage: jboolean) -> void,
    export = "Java_dev_doona_android_vpn_NativeCore_sampleTraffic",
    error_policy = ThrowInternal,
};

fn sample_traffic(env: &mut Env, _this: JObject, usage: jboolean) -> Result<()> {
    if engine::sample_traffic(usage).is_err() {
        throw_internal(env);
    }
    Ok(())
}

#[allow(deprecated)]
const _: NativeMethod = native_method! {
    java_type = "dev.doona.android.vpn.NativeCore",
    fn await_tunnel_failure(last_epoch: jlong) -> JString,
    export = "Java_dev_doona_android_vpn_NativeCore_awaitTunnelFailure",
    error_policy = ThrowInternal,
};

fn await_tunnel_failure<'local>(
    env: &mut Env<'local>,
    _this: JObject<'local>,
    last_epoch: jlong,
) -> Result<JString<'local>> {
    // The app passes back an epoch honk reported, never a negative one.
    match engine::await_tunnel_failure(last_epoch as u64) {
        Ok(event) => env.new_string(event),
        Err(_) => {
            throw_internal(env);
            Ok(JString::null())
        }
    }
}

#[allow(deprecated)]
const _: NativeMethod = native_method! {
    java_type = "dev.doona.android.vpn.NativeCore",
    fn network_changed(dns: JString) -> void,
    export = "Java_dev_doona_android_vpn_NativeCore_networkChanged",
    error_policy = ThrowInternal,
};

fn network_changed<'local>(
    env: &mut Env<'local>,
    _this: JObject<'local>,
    dns: JString<'local>,
) -> Result<()> {
    if engine::network_changed(&dns.try_to_string(env)?).is_err() {
        throw_internal(env);
    }
    Ok(())
}

#[allow(deprecated)]
const _: NativeMethod = native_method! {
    java_type = "dev.doona.android.vpn.NativeCore",
    fn dae_http_origins(text: JString) -> JString,
    export = "Java_dev_doona_android_vpn_NativeCore_daeHttpOriginsJson",
    error_policy = ThrowInternal,
};

fn dae_http_origins<'local>(
    env: &mut Env<'local>,
    _this: JObject<'local>,
    text: JString<'local>,
) -> Result<JString<'local>> {
    let origins = http_origins(&text.try_to_string(env)?);
    env.new_string(serde_json::json!(origins).to_string())
}

// This parses the picked file only; honk's store resolves includes during validation.
fn http_origins(text: &str) -> Vec<String> {
    use honk_config::parser::parse_dae_config_with_detailed_diagnostics;

    parse_dae_config_with_detailed_diagnostics(text, &mut Vec::new())
        .into_iter()
        .flat_map(|config| config.subscriptions)
        .filter_map(|subscription| url::Url::parse(&subscription.url).ok())
        .filter(|url| url.scheme() == "http")
        .map(|url| url.origin().ascii_serialization())
        .collect()
}

#[allow(deprecated)]
const _: NativeMethod = native_method! {
    java_type = "dev.doona.android.vpn.NativeCore",
    fn api(method: JString, path: JString, body: JString, headers: JMap) -> JObject,
    export = "Java_dev_doona_android_vpn_NativeCore_api",
    error_policy = ThrowInternal,
};

fn api<'local>(
    env: &mut Env<'local>,
    _this: JObject<'local>,
    method: JString<'local>,
    path: JString<'local>,
    body: JString<'local>,
    headers: JMap<'local>,
) -> Result<JObject<'local>> {
    let method = method.try_to_string(env)?;
    let path = path.try_to_string(env)?;
    let body = optional_string(env, &body)?;
    let headers = pairs(env, &headers)?;
    let Ok(reply) = engine::api(&method, &path, body, &headers) else {
        throw_internal(env);
        return Ok(JObject::null());
    };
    response(env, reply)
}

/// A `NativeResponse` of `reply`.
fn response<'local>(env: &mut Env<'local>, reply: Reply) -> Result<JObject<'local>> {
    let text = env.new_string(reply.body)?;
    env.new_object(
        jni_str!("dev/doona/android/honk/NativeResponse"),
        jni_sig!("(ILjava/lang/String;J)V"),
        &[
            JValue::Int(jint::from(reply.status)),
            JValue::Object(&text),
            JValue::Long(i64::from(reply.retry_after_secs)),
        ],
    )
}

#[allow(deprecated)]
const _: NativeMethod = native_method! {
    java_type = "dev.doona.android.vpn.NativeCore",
    fn stream_open(path: JString, last_event_id: JString) -> jlong,
    export = "Java_dev_doona_android_vpn_NativeCore_streamOpen",
    error_policy = ThrowInternal,
};

fn stream_open<'local>(
    env: &mut Env<'local>,
    _this: JObject<'local>,
    path: JString<'local>,
    last_event_id: JString<'local>,
) -> Result<jlong> {
    let path = path.try_to_string(env)?;
    let last = optional_string(env, &last_event_id)?;
    match engine::stream_open(&path, last.as_deref()) {
        // Handles count up from 1, far below `jlong::MAX`.
        Ok(handle) => Ok(handle as jlong),
        Err(_) => {
            throw_internal(env);
            Ok(0)
        }
    }
}

#[allow(deprecated)]
const _: NativeMethod = native_method! {
    java_type = "dev.doona.android.vpn.NativeCore",
    fn stream_next(handle: jlong) -> JObject,
    export = "Java_dev_doona_android_vpn_NativeCore_streamNext",
    error_policy = ThrowInternal,
};

/// A `NativeEvent`, the `NativeResponse` honk refused the stream with, or null for the end.
fn stream_next<'local>(
    env: &mut Env<'local>,
    _this: JObject<'local>,
    handle: jlong,
) -> Result<JObject<'local>> {
    match engine::stream_next(handle as u64) {
        StreamItem::Event(event) => {
            let id = null_or(env, event.id)?;
            let name = env.new_string(event.event)?;
            let data = env.new_string(event.data)?;
            env.new_object(
                jni_str!("dev/doona/android/honk/NativeEvent"),
                jni_sig!("(Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;)V"),
                &[
                    JValue::Object(&id),
                    JValue::Object(&name),
                    JValue::Object(&data),
                ],
            )
        }
        StreamItem::Refused(reply) => response(env, reply),
        StreamItem::End => Ok(JObject::null()),
    }
}

#[allow(deprecated)]
const _: NativeMethod = native_method! {
    java_type = "dev.doona.android.vpn.NativeCore",
    fn stream_close(handle: jlong) -> void,
    export = "Java_dev_doona_android_vpn_NativeCore_streamClose",
    error_policy = ThrowInternal,
};

fn stream_close(_env: &mut Env, _this: JObject, handle: jlong) -> Result<()> {
    engine::stream_close(handle as u64);
    Ok(())
}

/// A `Map<String, String>`'s entries; each iteration's references go before the next.
fn pairs(env: &mut Env<'_>, map: &JMap<'_>) -> Result<Vec<(String, String)>> {
    let mut pairs = Vec::new();
    if map.is_null() {
        return Ok(pairs);
    }
    let mut entries = map.iter(env)?;
    while let Some(entry) = entries.next(env)? {
        let entry = entry.auto();
        let (key, value) = (entry.key(env)?, entry.value(env)?);
        let key = env.cast_local::<JString>(key)?.auto();
        let value = env.cast_local::<JString>(value)?.auto();
        pairs.push((key.try_to_string(env)?, value.try_to_string(env)?));
    }
    Ok(pairs)
}

#[cfg(test)]
#[path = "jni_tests.rs"]
mod tests;
