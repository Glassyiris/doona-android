//! JVM callbacks that tie honk's native threads to Android's VPN service:
//! - [`protector`] — `SocketProtector.protectFor(int, int)` (`Network.bindSocket` + `VpnService.protect`)
//! - [`owners`] — `ConnectionOwners.owner(int, byte[], int, byte[], int)` (`ConnectivityManager.getConnectionOwnerUid`)
//! - [`network_resolver`] — `HostResolver.resolve(String)` (`Network.getAllByName`, fail-closed)
//! - [`attach_hooks`] — permanent JVM attachment on honk worker thread start.

use honk_core::control::UidResolver;
use honk_core::embed::{NetworkResolver, SocketPurpose, ThreadHooks};
use honk_outbound::util::SocketProtector;
use jni::objects::{
    Global, IntoAuto as _, JByteArray, JMethodID, JObject, JObjectArray, JValue, JValueOwned,
};
use jni::signature::{MethodSignature, ReturnType};
use jni::strings::JNIStr;
use jni::sys::jvalue;
use jni::{Env, JavaVM, jni_sig, jni_str};
use std::io;
use std::net::{IpAddr, Ipv4Addr, Ipv6Addr, SocketAddr};
use std::os::fd::RawFd;
use std::sync::Arc;

const PURPOSE_PROXY_OR_CONTROL: i32 = 0;
const PURPOSE_RULE_DIRECT: i32 = 1;
const PURPOSE_APP_DIRECT: i32 = 2;

/// Global reference and cached method ID resolved on the calling Java thread so native honk
/// threads invoke callbacks without per-call class lookups.
struct JavaCallback {
    vm: JavaVM,
    target: Global<JObject<'static>>,
    method: JMethodID,
    returns: ReturnType,
}

impl JavaCallback {
    fn new<'sig, 'args>(
        env: &mut Env<'_>,
        target: &JObject<'_>,
        name: &JNIStr,
        sig: impl AsRef<MethodSignature<'sig, 'args>>,
    ) -> jni::errors::Result<Self> {
        let sig = sig.as_ref();
        let class = env.get_object_class(target)?;
        Ok(Self {
            vm: env.get_java_vm()?,
            target: env.new_global_ref(target)?,
            method: env.get_method_id(&class, name, sig)?,
            returns: sig.ret(),
        })
    }

    /// SAFETY: `args` must match the descriptor passed to [`Self::new`].
    unsafe fn invoke<'local>(
        &self,
        env: &mut Env<'local>,
        args: &[jvalue],
    ) -> jni::errors::Result<JValueOwned<'local>> {
        // SAFETY: `self.method` and `self.returns` derive from the same descriptor on `target`.
        unsafe { env.call_method_unchecked(&self.target, self.method, self.returns, args) }
    }
}

struct JavaProtector(JavaCallback);

/// Wraps the app's `SocketProtector.protectFor(int, int)` for whatever honk thread dials.
pub(crate) fn protector(
    env: &mut Env<'_>,
    target: &JObject<'_>,
) -> jni::errors::Result<Arc<dyn SocketProtector>> {
    let cb = JavaCallback::new(env, target, jni_str!("protectFor"), jni_sig!("(II)Z"))?;
    Ok(Arc::new(JavaProtector(cb)))
}

impl SocketProtector for JavaProtector {
    fn protect(&self, fd: RawFd) -> io::Result<()> {
        self.protect_for(fd, SocketPurpose::ProxyOrControl)
    }

    fn protect_for(&self, fd: RawFd, purpose: SocketPurpose) -> io::Result<()> {
        let code = match purpose {
            SocketPurpose::ProxyOrControl => PURPOSE_PROXY_OR_CONTROL,
            SocketPurpose::RuleDirect => PURPOSE_RULE_DIRECT,
            SocketPurpose::AppDirect => PURPOSE_APP_DIRECT,
        };
        let called = self.0.vm.attach_current_thread_for_scope(|env| {
            let args = [JValue::Int(fd).as_jni(), JValue::Int(code).as_jni()];
            // SAFETY: descriptor `(II)Z` matches `protectFor(int, int)`.
            unsafe { self.0.invoke(env, &args) }?.z()
        });
        match called {
            Ok(true) => Ok(()),
            Ok(false) => Err(io::Error::new(
                io::ErrorKind::PermissionDenied,
                "SocketProtector.protectFor refused the socket",
            )),
            Err(_) => Err(io::Error::other("SocketProtector.protectFor failed")),
        }
    }
}

/// Wraps `ConnectionOwners.owner(int, byte[], int, byte[], int)` with raw IP slices; a negative
/// uid, failed call, or Java exception yields `None`.
pub(crate) fn owners(env: &mut Env<'_>, target: &JObject<'_>) -> jni::errors::Result<UidResolver> {
    let cb = JavaCallback::new(env, target, jni_str!("owner"), jni_sig!("(I[BI[BI)I"))?;
    Ok(Arc::new(move |proto, local, remote| {
        lookup_owner(&cb, proto, local, remote)
    }))
}

fn lookup_owner(
    cb: &JavaCallback,
    protocol: u8,
    local: SocketAddr,
    remote: SocketAddr,
) -> Option<u32> {
    let called = cb.vm.attach_current_thread_for_scope(|env| {
        let local_ip = ip_bytes(env, local.ip())?;
        let remote_ip = ip_bytes(env, remote.ip())?;
        let args = [
            JValue::Int(i32::from(protocol)).as_jni(),
            JValue::Object(&local_ip).as_jni(),
            JValue::Int(i32::from(local.port())).as_jni(),
            JValue::Object(&remote_ip).as_jni(),
            JValue::Int(i32::from(remote.port())).as_jni(),
        ];
        // SAFETY: descriptor `(I[BI[BI)I` matches `owner(int, byte[], int, byte[], int)`.
        unsafe { cb.invoke(env, &args) }?.i()
    });
    called.ok().and_then(|uid| u32::try_from(uid).ok())
}

fn ip_bytes<'local>(env: &mut Env<'local>, ip: IpAddr) -> jni::errors::Result<JByteArray<'local>> {
    match ip {
        IpAddr::V4(v4) => env.byte_array_from_slice(&v4.octets()),
        IpAddr::V6(v6) => env.byte_array_from_slice(&v6.octets()),
    }
}

/// Wraps `HostResolver.resolve(String): Array<ByteArray>?` (`Network.getAllByName`), failing
/// closed on null, empty, or exception.
pub(crate) fn network_resolver(
    env: &mut Env<'_>,
    target: &JObject<'_>,
) -> jni::errors::Result<NetworkResolver> {
    let cb = JavaCallback::new(
        env,
        target,
        jni_str!("resolve"),
        jni_sig!("(Ljava/lang/String;)[[B"),
    )?;
    Ok(Arc::new(move |host: &str| resolve_host(&cb, host)))
}

fn resolve_host(cb: &JavaCallback, host: &str) -> io::Result<Vec<IpAddr>> {
    let called = cb.vm.attach_current_thread_for_scope(|env| {
        let host = env.new_string(host)?;
        let args = [JValue::Object(&host).as_jni()];
        // SAFETY: descriptor `(Ljava/lang/String;)[[B` matches `resolve(String)`.
        let raw = unsafe { cb.invoke(env, &args) }?.l()?;
        if raw.is_null() {
            return Ok(Vec::new());
        }
        // SAFETY: `(Ljava/lang/String;)[[B` returns a `byte[][]` local reference.
        let rows = unsafe { JObjectArray::<JByteArray>::from_raw(env, raw.into_raw()) };
        decode_ip_rows(env, &rows)
    });
    match called {
        Ok(ips) if !ips.is_empty() => Ok(ips),
        _ => Err(io::Error::new(
            io::ErrorKind::NotFound,
            "host DNS resolution failed",
        )),
    }
}

fn decode_ip_rows(
    env: &mut Env<'_>,
    rows: &JObjectArray<'_, JByteArray<'_>>,
) -> jni::errors::Result<Vec<IpAddr>> {
    let len = rows.len(env)?;
    let mut ips = Vec::with_capacity(len);
    for index in 0..len {
        let item = rows.get_element(env, index)?.auto();
        if item.is_null() {
            continue;
        }
        let bytes = env.convert_byte_array(&*item)?;
        if let Ok(octets) = <[u8; 4]>::try_from(bytes.as_slice()) {
            ips.push(IpAddr::V4(Ipv4Addr::from(octets)));
        } else if let Ok(octets) = <[u8; 16]>::try_from(bytes.as_slice()) {
            ips.push(IpAddr::V6(Ipv6Addr::from(octets)));
        }
    }
    Ok(ips)
}

/// Hooks that attach each honk thread to the JVM once, when it starts. The jni crate's permanent
/// attach detaches the thread when it exits, so nothing runs when it stops.
pub(crate) fn attach_hooks(vm: JavaVM) -> ThreadHooks {
    ThreadHooks {
        on_start: Some(Arc::new(move || attach(&vm))),
        on_stop: None,
    }
}

fn attach(vm: &JavaVM) {
    if let Err(e) = vm.attach_current_thread(|_| Ok::<_, jni::errors::Error>(())) {
        log::warn!("attaching a honk thread failed: {e}");
    }
}
