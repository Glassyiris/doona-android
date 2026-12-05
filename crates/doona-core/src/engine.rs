//! The process's one honk engine (`EmbeddedRuntime`), opened once and kept for the life of the
//! process, and the plain Rust calls `jni.rs` makes on it: open, state, the tunnel, the network
//! and the in-process API. Each call blocks the calling thread (a Kotlin IO thread) on honk's
//! runtime. Also the two pieces that tie honk's threads to the JVM: the socket protector, which
//! calls `VpnService.protect`, and the thread hooks that attach honk's threads.

use crate::diag::crash;
use axum::body::Body;
use axum::http::{Method, Request, StatusCode, header};
use honk_core::embed::{EmbedOptions, EmbedStartError, EmbeddedRuntime, ThreadHooks, TunnelConfig};
use honk_core::native_api::{ApiError, ConnectionTrackingGuard, ErrorCode};
use honk_outbound::util::SocketProtector;
use jni::objects::{Global, JObject, JValue};
use jni::signature::{Primitive, ReturnType};
use jni::{Env, JavaVM, jni_sig, jni_str};
use std::io;
use std::os::fd::{BorrowedFd, RawFd};
use std::path::PathBuf;
use std::sync::atomic::{AtomicU64, Ordering::Relaxed};
use std::sync::{Arc, Mutex, OnceLock, PoisonError};
use tower::ServiceExt as _;

/// The most of a response body the API reads.
const MAX_BODY: usize = 4 << 20;

/// What `open` needs. `crash_dir` is the app's crash directory, shared with `CrashFiles.kt`.
pub struct Options {
    pub data_dir: PathBuf,
    pub crash_dir: PathBuf,
    pub config: PathBuf,
    pub worker_threads: usize,
    pub hooks: ThreadHooks,
}

/// An API answer: the status and the body as text.
#[derive(Debug)]
pub struct Reply {
    pub status: u16,
    pub body: String,
}

struct Engine {
    runtime: EmbeddedRuntime,
    router: axum::Router,
    /// Kept for the process's life: honk tracks connections only while it is held.
    _tracking: ConnectionTrackingGuard,
}

/// Published once `open` succeeds, recovery included.
static ENGINE: OnceLock<Engine> = OnceLock::new();
/// Serializes `open`: a second caller waits for the first and then finds the engine.
static OPENING: Mutex<()> = Mutex::new(());

/// Opens the engine, unless it is open: none when it is (in recovery too), else honk's
/// `EmbedStartError` as JSON. The crash files go to `crash_dir` before honk starts a thread.
pub fn open(options: Options) -> Option<String> {
    let _opening = OPENING.lock().unwrap_or_else(PoisonError::into_inner);
    if ENGINE.get().is_some() {
        return None;
    }
    crash::report_to(options.crash_dir);
    crate::panics::install();
    let mut embed = EmbedOptions::new(options.data_dir, options.config);
    embed.worker_threads = options.worker_threads;
    embed.thread_hooks = options.hooks;
    let runtime = match EmbeddedRuntime::open(embed) {
        Ok(runtime) => runtime,
        Err(error) => return Some(error_json(&error)),
    };
    let engine = runtime.engine();
    let (router, tracking) = (engine.api_router(), engine.enable_connection_tracking());
    let _ = ENGINE.set(Engine {
        runtime,
        router,
        _tracking: tracking,
    });
    None
}

/// `standby`, `running`, `failed`, `recovery`, `closed`, or `unopened` before `open` succeeds.
pub fn state() -> &'static str {
    match ENGINE.get() {
        Some(e) => e.runtime.handle().block_on(e.runtime.engine().state()),
        None => "unopened",
    }
}

/// Starts the tunnel on a duplicate of `tun`, which honk then owns: none when it runs, else the
/// error as JSON.
pub fn start_tunnel(
    tun: BorrowedFd<'_>,
    mtu: i32,
    dns: &str,
    protector: Arc<dyn SocketProtector>,
) -> Option<String> {
    let Some(e) = ENGINE.get() else {
        return Some(internal("the engine is not open"));
    };
    let Ok(mtu) = u16::try_from(mtu) else {
        return Some(internal("the MTU is out of range"));
    };
    let tun = match tun.try_clone_to_owned() {
        Ok(tun) => tun,
        Err(e) => {
            return Some(error_json(&EmbedStartError::TunnelIo {
                summary: "cannot duplicate the tun descriptor".to_owned(),
                os_errno: e.raw_os_error(),
            }));
        }
    };
    let config = TunnelConfig {
        tun_fd: tun,
        mtu,
        protector,
        fallback_dns: match crate::fallback_dns::servers(dns) {
            Ok(servers) => servers,
            Err(_) => return Some(internal("invalid fallback DNS")),
        },
    };
    let started = e
        .runtime
        .handle()
        .block_on(e.runtime.engine().start_tunnel(config));
    started.err().map(|error| error_json(&error))
}

/// Returns the state only after honk reclaimed the capture and flushed both stores.
pub fn stop_tunnel() -> io::Result<&'static str> {
    if let Some(e) = ENGINE.get()
        && let Err(error) = e
            .runtime
            .handle()
            .block_on(e.runtime.engine().stop_tunnel())
        && !error.is::<honk_core::embed::WorkerExited>()
    {
        return Err(io::Error::other(error));
    }
    Ok(state())
}

/// Sample on the host's clock. Usage writes need only the slower session deadline.
pub fn sample_traffic(usage: bool) -> io::Result<()> {
    let e = ENGINE
        .get()
        .ok_or_else(|| io::Error::other("engine not open"))?;
    let engine = e.runtime.engine();
    e.runtime.handle().block_on(async {
        engine
            .sample_traffic_now()
            .await
            .map_err(io::Error::other)?;
        if usage {
            engine.sample_usage_now().await.map_err(io::Error::other)?;
        }
        Ok(())
    })
}

/// Waits on honk's retained failure epoch, never on its lifecycle lock. An idle capture ends the wait.
pub fn await_tunnel_failure(last_epoch: i64) -> io::Result<String> {
    use honk_core::embed::TunnelState;
    let e = ENGINE
        .get()
        .ok_or_else(|| io::Error::other("engine not open"))?;
    let mut rx = e.runtime.engine().subscribe_tunnel_state();
    let last = u64::try_from(last_epoch).unwrap_or(0);
    e.runtime.handle().block_on(async {
        let state = rx
            .wait_for(|s| {
                matches!(s, TunnelState::Idle)
                    || matches!(s, TunnelState::Failed { epoch, .. } if *epoch > last)
            })
            .await
            .map_err(io::Error::other)?;
        match &*state {
            TunnelState::Failed { epoch, reason } => {
                Ok(serde_json::json!({"epoch":epoch,"reason":reason}).to_string())
            }
            _ => Ok(String::new()),
        }
    })
}

/// Notify only for a valid snapshot; malformed input must never clear existing resolvers.
pub fn network_changed(dns: &str) -> io::Result<()> {
    let servers = crate::fallback_dns::servers(dns).map_err(io::Error::other)?;
    if let Some(e) = ENGINE.get() {
        e.runtime
            .handle()
            .block_on(e.runtime.engine().network_changed(servers))
            .map_err(io::Error::other)?;
    }
    Ok(())
}

/// One call of honk's in-process API. Before the engine is published it answers 503 with honk's
/// error envelope, without waiting for an `open` in progress. A body without a content type is
/// sent as JSON. The error is a request that cannot be built, or a body past [`MAX_BODY`].
pub fn api(
    method: &str,
    path: &str,
    body: Option<String>,
    headers: &[(String, String)],
) -> Result<Reply, axum::Error> {
    let Some(e) = ENGINE.get() else {
        return Ok(unavailable());
    };
    let mut request = Request::builder()
        .method(Method::from_bytes(method.as_bytes()).map_err(axum::Error::new)?)
        .uri(path);
    for (name, value) in headers {
        request = request.header(name, value);
    }
    let typed = headers
        .iter()
        .any(|(name, _)| name.eq_ignore_ascii_case(header::CONTENT_TYPE.as_str()));
    if body.is_some() && !typed {
        request = request.header(header::CONTENT_TYPE, "application/json");
    }
    let request = request
        .body(body.map_or_else(Body::empty, Body::from))
        .map_err(axum::Error::new)?;
    let router = e.router.clone();
    e.runtime.handle().block_on(async move {
        let Ok(response) = router.oneshot(request).await;
        let status = response.status().as_u16();
        let bytes = axum::body::to_bytes(response.into_body(), MAX_BODY).await?;
        let body = String::from_utf8_lossy(&bytes).into_owned();
        Ok(Reply { status, body })
    })
}

/// honk's own answer while its control plane is not there.
fn unavailable() -> Reply {
    let error = ApiError::new(
        StatusCode::SERVICE_UNAVAILABLE,
        ErrorCode::TemporarilyUnavailable,
        "Embedded control plane is not available",
        None,
    );
    Reply {
        status: StatusCode::SERVICE_UNAVAILABLE.as_u16(),
        body: serde_json::to_string(&error).unwrap_or_default(),
    }
}

/// An `internal` start error as JSON.
pub(crate) fn internal(summary: &str) -> String {
    error_json(&EmbedStartError::Internal {
        summary: summary.to_owned(),
    })
}

fn error_json(error: &EmbedStartError) -> String {
    serde_json::to_string(error).unwrap_or_else(|_| r#"{"kind":"internal","summary":""}"#.into())
}

/// Calls the app's `SocketProtector.protect(int)`, which calls `VpnService.protect`, on whatever
/// honk thread dials. The method was looked up on the starting Java thread, so no class lookup
/// happens on a native thread.
pub(crate) struct JavaProtector {
    vm: JavaVM,
    target: Global<JObject<'static>>,
    protect: jni::objects::JMethodID,
    protected: AtomicU64,
}

impl JavaProtector {
    /// Takes the VM, a global reference to `target` and its `protect(I)Z`.
    pub(crate) fn new(env: &mut Env<'_>, target: &JObject<'_>) -> jni::errors::Result<Self> {
        let class = env.get_object_class(target)?;
        let protect = env.get_method_id(&class, jni_str!("protect"), jni_sig!("(I)Z"))?;
        Ok(JavaProtector {
            vm: env.get_java_vm()?,
            target: env.new_global_ref(target)?,
            protect,
            protected: AtomicU64::new(0),
        })
    }
}

impl SocketProtector for JavaProtector {
    /// A thread the hooks attached calls at once; any other is attached for the call and detached
    /// after. The call's local references go with its frame. `false`, or an exception, which the
    /// attach clears, refuses the dial.
    fn protect(&self, fd: RawFd) -> io::Result<()> {
        let called = self.vm.attach_current_thread_for_scope(|env| {
            let fd = JValue::Int(fd).as_jni();
            let returns = ReturnType::Primitive(Primitive::Boolean);
            // SAFETY: `protect` was looked up on the class of `target` with descriptor (I)Z, which
            // takes this one int and returns this boolean.
            unsafe { env.call_method_unchecked(&self.target, self.protect, returns, &[fd]) }?.z()
        });
        match called {
            Ok(true) => {
                let n = self.protected.fetch_add(1, Relaxed) + 1;
                log::debug!("sockets protected: {n}");
                Ok(())
            }
            Ok(false) => Err(io::Error::new(
                io::ErrorKind::PermissionDenied,
                "VpnService.protect refused the socket",
            )),
            Err(_) => Err(io::Error::other("SocketProtector.protect failed")),
        }
    }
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

#[cfg(test)]
#[path = "engine_tests.rs"]
mod tests;
