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
//! `NativeResponse`, `Map`).

use crate::engine::{self, JavaProtector, Options};
use jni::errors::{ErrorPolicy, Result};
use jni::objects::{IntoAuto as _, JMap, JObject, JString, JValue};
use jni::sys::{jboolean, jint, jlong};
use jni::{Env, NativeMethod, jni_sig, jni_str, native_method};
use std::os::fd::BorrowedFd;
use std::path::PathBuf;
use std::sync::{Arc, Once};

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

#[allow(deprecated)]
const _: NativeMethod = native_method! {
    java_type = "dev.doona.android.vpn.NativeCore",
    fn open(data_dir: JString, crash_dir: JString, config_path: JString, worker_threads: jint) -> JString,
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
) -> Result<JString<'local>> {
    let options = Options {
        data_dir: PathBuf::from(data_dir.try_to_string(env)?),
        crash_dir: PathBuf::from(crash_dir.try_to_string(env)?),
        config: PathBuf::from(config_path.try_to_string(env)?),
        worker_threads: usize::try_from(worker_threads).unwrap_or(0),
        hooks: engine::attach_hooks(env.get_java_vm()?),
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
    fn start_tunnel(tun_fd: jint, mtu: jint, dns: JString, protector: JObject) -> JString,
    export = "Java_dev_doona_android_vpn_NativeCore_startTunnel",
    error_policy = ThrowInternal,
};

fn start_tunnel<'local>(
    env: &mut Env<'local>,
    _this: JObject<'local>,
    tun_fd: jint,
    mtu: jint,
    dns: JString<'local>,
    protector: JObject<'local>,
) -> Result<JString<'local>> {
    let dns = dns.try_to_string(env)?;
    let protector = Arc::new(JavaProtector::new(env, &protector)?);
    let failed = if tun_fd < 0 {
        Some(engine::internal("no tun descriptor"))
    } else {
        // SAFETY: the caller keeps `tun_fd` open for this call; honk gets its own duplicate.
        let tun = unsafe { BorrowedFd::borrow_raw(tun_fd) };
        engine::start_tunnel(tun, mtu, &dns, protector)
    };
    null_or(env, failed)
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
    match engine::await_tunnel_failure(last_epoch) {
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
    let body = if body.is_null() {
        None
    } else {
        Some(body.try_to_string(env)?)
    };
    let headers = pairs(env, &headers)?;
    let Ok(reply) = engine::api(&method, &path, body, &headers) else {
        throw_internal(env);
        return Ok(JObject::null());
    };
    let text = env.new_string(reply.body)?;
    env.new_object(
        jni_str!("dev/doona/android/honk/NativeResponse"),
        jni_sig!("(ILjava/lang/String;)V"),
        &[JValue::Int(jint::from(reply.status)), JValue::Object(&text)],
    )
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
