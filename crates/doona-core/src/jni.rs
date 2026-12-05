//! Instance methods of the Kotlin singletons. jni's non-raw native_method wraps every call in
//! catch_unwind; its ABI check uses a deprecated atomic operation on Rust 1.100 (jni-rs#846).
use crate::Result;
use crate::bridge::{self, Host};
use crate::protect::JavaProtector;
use http::{HeaderMap, HeaderName, HeaderValue};
use jni::errors::{self, ErrorPolicy};
use jni::objects::{IntoAuto, JMap, JObject, JString};
use jni::sys::{jboolean, jint, jlong};
use jni::{Env, NativeMethod, bind_java_type, jni_str, native_method};
use std::os::fd::BorrowedFd;
use std::sync::{Arc, LazyLock, Once};

static HOST: LazyLock<Host> = LazyLock::new(Host::default);

bind_java_type! {
    JResponse => dev.doona.android.honk.NativeResponse,
    constructors { fn new(status: jint, body: JString) },
}

struct ThrowInternal;

fn internal<T: Default>(env: &mut Env) -> errors::Result<T> {
    if !env.exception_check() {
        let _ = env.throw_new(
            jni_str!("java/lang/IllegalStateException"),
            jni_str!("internal"),
        );
    }
    Ok(T::default())
}

impl<T: Default> ErrorPolicy<T, Box<dyn std::error::Error + Send + Sync>> for ThrowInternal {
    type Captures<'env: 'call, 'call> = ();

    fn on_error<'env: 'call, 'call>(
        env: &mut Env<'env>,
        _: &mut Self::Captures<'env, 'call>,
        error: Box<dyn std::error::Error + Send + Sync>,
    ) -> errors::Result<T> {
        log_failure();
        if !env.exception_check()
            && let Some(message) = crate::start_error::message(error.as_ref())
        {
            let _ = env.throw_new(
                jni_str!("java/lang/IllegalStateException"),
                jni::strings::JNIString::new(message),
            );
            return Ok(T::default());
        }
        internal(env)
    }

    fn on_panic<'env: 'call, 'call>(
        env: &mut Env<'env>,
        _: &mut Self::Captures<'env, 'call>,
        payload: Box<dyn std::any::Any + Send>,
    ) -> errors::Result<T> {
        if let Err(second) =
            std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| drop(payload)))
        {
            std::mem::forget(second);
        }
        internal(env)
    }
}

// Never install android_logger globally: embedded honk needs that slot for its own subscriber.
// Logcat receives only this module's fixed records, never honk's URLs, node names or errors.
fn log_failure() {
    #[cfg(target_os = "android")]
    {
        use log::Log;
        static LOGGER: LazyLock<android_logger::AndroidLogger> = LazyLock::new(|| {
            android_logger::AndroidLogger::new(
                android_logger::Config::default()
                    .with_tag("doona-core")
                    .with_filter(
                        android_logger::FilterBuilder::new()
                            .filter_module("doonacore", log::LevelFilter::Info)
                            .build(),
                    ),
            )
        });
        LOGGER.log(
            &log::Record::builder()
                .target(module_path!())
                .level(log::Level::Error)
                .args(format_args!("JNI call failed"))
                .build(),
        );
    }
}

fn install_quiet_panic_hook() {
    static ONCE: Once = Once::new();
    ONCE.call_once(|| std::panic::set_hook(Box::new(|_| {})));
}

macro_rules! native {
    ($export:literal, $($signature:tt)*) => {
        #[allow(deprecated)]
        const _: NativeMethod = native_method! {
            java_type = "dev.doona.android.vpn.NativeCore",
            type_map = { JResponse => dev.doona.android.honk.NativeResponse },
            $($signature)*,
            export = $export,
            error_policy = ThrowInternal,
        };
    };
}

native!("Java_dev_doona_android_vpn_NativeCore_open", fn open(dir: JString, config: JString, workers: jint, dns: JString) -> JString);
fn open<'a>(
    env: &mut Env<'a>,
    _: JObject<'a>,
    dir: JString<'a>,
    config: JString<'a>,
    workers: jint,
    dns: JString<'a>,
) -> Result<JString<'a>> {
    install_quiet_panic_hook();
    let core = HOST.open(|| {
        bridge::options(
            dir.try_to_string(env)?,
            config.try_to_string(env)?,
            workers,
            &dns.try_to_string(env)?,
        )
    })?;
    Ok(env.new_string(core.opened)?)
}

fn header_text(env: &mut Env, value: JObject) -> Result<String> {
    Ok(JString::cast_local(env, value)?.auto().try_to_string(env)?)
}

fn headers(env: &mut Env, map: JMap) -> Result<HeaderMap> {
    let mut headers = HeaderMap::new();
    let mut iter = map.iter(env)?;
    while let Some(entry) = iter.next(env)? {
        let entry = entry.auto();
        let key = entry.key(env)?;
        let key = header_text(env, key)?;
        let value = entry.value(env)?;
        headers.append(
            HeaderName::from_bytes(key.as_bytes())?,
            HeaderValue::from_str(&header_text(env, value)?)?,
        );
    }
    Ok(headers)
}

native!("Java_dev_doona_android_vpn_NativeCore_api", fn api(method: JString, path: JString, body: JString, headers: JMap) -> JResponse);
fn api<'a>(
    env: &mut Env<'a>,
    _: JObject<'a>,
    method: JString<'a>,
    path: JString<'a>,
    body: JString<'a>,
    map: JMap<'a>,
) -> Result<JResponse<'a>> {
    let (status, body) = HOST.get()?.api(
        &method.try_to_string(env)?,
        &path.try_to_string(env)?,
        (!body.is_null())
            .then(|| body.try_to_string(env))
            .transpose()?,
        headers(env, map)?,
    )?;
    let body = env.new_string(body)?;
    Ok(JResponse::new(env, i32::from(status), &body)?)
}

native!("Java_dev_doona_android_vpn_NativeCore_start", fn start(tun_fd: jint, mtu: jint, dns: JString, service: JObject) -> void);
fn start<'a>(
    env: &mut Env<'a>,
    _: JObject<'a>,
    tun_fd: jint,
    mtu: jint,
    dns: JString<'a>,
    service: JObject<'a>,
) -> Result<()> {
    if tun_fd < 0 {
        return Err("invalid tunnel descriptor".into());
    }
    // SAFETY: the host holds the descriptor open through this synchronous call. start clones it.
    let tun = unsafe { BorrowedFd::borrow_raw(tun_fd) };
    HOST.get()?.start(
        tun,
        mtu.try_into()?,
        crate::fallback_dns::servers(&dns.try_to_string(env)?)?,
        Arc::new(JavaProtector::new(env, service)?),
    )
}

native!("Java_dev_doona_android_vpn_NativeCore_stop", fn stop() -> void);
fn stop<'a>(_: &mut Env<'a>, _: JObject<'a>) -> Result<()> {
    HOST.get()?.stop()
}

native!("Java_dev_doona_android_vpn_NativeCore_networkChanged", fn network_changed(dns: JString) -> void);
fn network_changed<'a>(env: &mut Env<'a>, _: JObject<'a>, dns: JString<'a>) -> Result<()> {
    HOST.get()?.network_changed(&dns.try_to_string(env)?)
}

native!("Java_dev_doona_android_vpn_NativeCore_sampleTraffic", fn sample_traffic(include_usage: jboolean) -> void);
fn sample_traffic<'a>(_: &mut Env<'a>, _: JObject<'a>, include_usage: jboolean) -> Result<()> {
    HOST.get()?.sample(include_usage)
}

native!("Java_dev_doona_android_vpn_NativeCore_awaitTunnelFailure", fn await_tunnel_failure(last_epoch: jlong) -> JString);
fn await_tunnel_failure<'a>(
    env: &mut Env<'a>,
    _: JObject<'a>,
    last_epoch: jlong,
) -> Result<JString<'a>> {
    Ok(env.new_string(HOST.get()?.await_failure(last_epoch)?)?)
}

#[cfg(feature = "fault-hook")]
#[allow(deprecated)]
const _: NativeMethod = native_method! {
    java_type = "dev.doona.android.vpn.DebugNativeFault",
    fn debug_fault() -> void,
    export = "Java_dev_doona_android_vpn_DebugNativeFault_debugFault",
    error_policy = ThrowInternal,
};

#[cfg(feature = "fault-hook")]
fn debug_fault<'a>(_: &mut Env<'a>, _: JObject<'a>) -> Result<()> {
    HOST.get()?.debug_fault()
}
