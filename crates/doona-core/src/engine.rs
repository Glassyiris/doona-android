//! The process's one honk engine (`EmbeddedRuntime`), opened once and kept for the life of the
//! process, and the plain Rust calls `jni.rs` makes on it: open, state, the tunnel, hot per-app
//! routing, the network, and the in-process API (unary requests and SSE streams). Each call blocks
//! the calling thread (a Kotlin IO thread) on honk's runtime.

use crate::diag::crash;
use crate::sse;
use axum::body::{Body, HttpBody as _};
use axum::http::{Method, Request, StatusCode, header};
use honk_core::control::UidResolver;
use honk_core::embed::{
    AppAction, AppRoutingMode, AppRoutingPolicy, EmbedOptions, EmbedStartError, EmbeddedRuntime,
    NetworkResolver, ThreadHooks, TunnelConfig, TunnelExitCode, TunnelState,
};
use honk_core::native_api::{ApiError, ConnectionTrackingGuard, ErrorCode};
use honk_outbound::util::SocketProtector;
use std::collections::BTreeMap;
use std::io;
use std::os::fd::BorrowedFd;
use std::path::PathBuf;
use std::pin::Pin;
use std::sync::atomic::{AtomicBool, AtomicU64, Ordering::Relaxed, Ordering::SeqCst};
use std::sync::{Arc, Mutex, MutexGuard, OnceLock, PoisonError};
use std::task::{Context, Poll, Waker, ready};
use tower::ServiceExt as _;

/// Maximum unary API response body (matches `MAX_RETAINED_BYTES = 16 MiB`).
const MAX_API_BODY: usize = 16 << 20;
/// Maximum buffered bytes for a single SSE event before closing the stream.
const MAX_SSE_EVENT: usize = 4 << 20;
/// Bare TUN memory budget (paired with `honk-core` `live_cap = budget / 4 = 8 MiB` at MTU 65535).
pub(crate) const TUN_MEMORY_BUDGET_BYTES: usize = 32 << 20;

const APP_ROUTING_NONE: i32 = 0;
const APP_ROUTING_BYPASS_LISTED: i32 = 1;
const APP_ROUTING_PROXY_ONLY_LISTED: i32 = 2;

/// What `open` needs. `crash_dir` is the app's crash directory, shared with `CrashFiles.kt`.
pub struct Options {
    pub data_dir: PathBuf,
    pub crash_dir: PathBuf,
    pub config: PathBuf,
    pub worker_threads: usize,
    pub hooks: ThreadHooks,
    pub network_resolver: Option<NetworkResolver>,
}

/// An API answer: the status and the body as text.
#[derive(Debug)]
pub struct Reply {
    pub status: u16,
    pub retry_after_secs: u32,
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

pub(crate) fn build_embed_options(options: Options) -> EmbedOptions {
    let mut embed = EmbedOptions::new(options.data_dir, options.config);
    embed.tun_memory_budget_bytes = TUN_MEMORY_BUDGET_BYTES;
    embed.logging.log_file = None;
    embed.worker_threads = options.worker_threads;
    embed.thread_hooks = options.hooks;
    embed.network_resolver = options.network_resolver;
    embed
}

/// Opens the engine, unless it is open: none when it is (in recovery too), else honk's
/// `EmbedStartError` as JSON. The crash files go to `crash_dir` before honk starts a thread.
pub fn open(options: Options) -> Option<String> {
    let _opening = OPENING.lock().unwrap_or_else(PoisonError::into_inner);
    if ENGINE.get().is_some() {
        return None;
    }
    crash::report_to(options.crash_dir.clone());
    crate::panics::install();
    let embed = build_embed_options(options);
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
/// error as JSON. honk asks `owners` for the app behind each new connection until the tunnel stops,
/// routes `AppDirect` virtual DNS queries targeting `virtual_dns_ips` to `fallback_dns`, and with
/// `ipv6_off` answers its AAAA questions with no address.
#[allow(clippy::too_many_arguments)]
pub fn start_tunnel(
    tun: BorrowedFd<'_>,
    mtu: i32,
    dns: &str,
    ipv6_off: bool,
    protector: Arc<dyn SocketProtector>,
    owners: UidResolver,
    network_resolver: Option<NetworkResolver>,
    virtual_dns_ips: &str,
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
    let Ok(fallback_dns) = crate::fallback_dns::servers(dns) else {
        return Some(internal("invalid fallback DNS"));
    };
    let Ok(virtual_dns_ips) = crate::fallback_dns::ips(virtual_dns_ips) else {
        return Some(internal("invalid virtual DNS IPs"));
    };
    let config = TunnelConfig {
        tun_fd: tun,
        mtu,
        protector,
        fallback_dns,
        network_resolver,
        disable_ipv6: ipv6_off,
        virtual_dns_ips,
    };
    let engine = e.runtime.engine();
    let started = e.runtime.handle().block_on(async {
        // Before the start, so the tunnel's first connections are looked up too.
        engine.set_uid_resolver(Some(owners)).await;
        let started = engine.start_tunnel(config).await;
        if started.is_err() {
            engine.set_uid_resolver(None).await;
        }
        started
    });
    started.err().map(|error| error_json(&error))
}

fn opened() -> io::Result<&'static Engine> {
    ENGINE
        .get()
        .ok_or_else(|| io::Error::other("engine not open"))
}

/// Atomically replaces honk's bare-TUN per-app routing policy without rebuilding the TUN device.
pub fn replace_app_routing_policy(
    mode: i32,
    uids: &[u32],
    unknown_direct: bool,
) -> io::Result<u64> {
    let e = opened()?;
    let unknown_uid = if unknown_direct {
        AppAction::Direct
    } else {
        AppAction::HonkPolicy
    };
    let mode = match mode {
        APP_ROUTING_NONE => None,
        APP_ROUTING_BYPASS_LISTED => Some(AppRoutingMode::BypassListed),
        APP_ROUTING_PROXY_ONLY_LISTED => Some(AppRoutingMode::ProxyOnlyListed),
        _ => {
            return Err(io::Error::new(
                io::ErrorKind::InvalidInput,
                "invalid app routing mode",
            ));
        }
    };
    let policy = mode.map(|mode| AppRoutingPolicy {
        mode,
        uids: uids.iter().copied().collect(),
        unknown_uid,
    });
    e.runtime
        .handle()
        .block_on(e.runtime.engine().replace_app_routing_policy(policy))
        .map_err(io::Error::other)
}

/// Logs a failed stop and returns the state; it is `standby` only if honk reclaimed the capture.
/// The owner lookup goes with the tunnel, failed stop or not.
pub fn stop_tunnel() -> io::Result<&'static str> {
    if let Some(e) = ENGINE.get() {
        let engine = e.runtime.engine();
        let prior_exit = match *engine.subscribe_tunnel_state().borrow() {
            TunnelState::Failed { code, os_errno, .. } => Some((code, os_errno)),
            _ => None,
        };
        let stopped = e.runtime.handle().block_on(async {
            let stopped = engine.stop_tunnel().await;
            engine.set_uid_resolver(None).await;
            stopped
        });
        *lock(&TUNNEL_EXIT) = None;
        if let Err(error) = stopped {
            let worker = error.downcast_ref::<honk_core::embed::WorkerExited>();
            *lock(&TUNNEL_EXIT) = Some(if worker.is_some() {
                let (code, os_errno) =
                    prior_exit.unwrap_or((TunnelExitCode::WorkerError, first_errno(&*error)));
                format_exit(code, os_errno)
            } else {
                log::warn!("stopping the tunnel failed: {error}");
                format_tagged_exit("other", first_errno(&*error))
            });
        }
    }
    Ok(state())
}

/// Structured summary of why the capture [`stop_tunnel`] last stopped had failed already.
static TUNNEL_EXIT: Mutex<Option<String>> = Mutex::new(None);

pub fn tunnel_exit() -> Option<String> {
    lock(&TUNNEL_EXIT).clone()
}

pub(crate) fn exit_code_tag(code: TunnelExitCode) -> &'static str {
    match code {
        TunnelExitCode::ReadError => "read_error",
        TunnelExitCode::WriteError => "write_error",
        TunnelExitCode::Eof => "eof",
        TunnelExitCode::EndpointClosed => "endpoint_closed",
        TunnelExitCode::OwnerDropped => "owner_dropped",
        TunnelExitCode::WorkerPanic => "worker_panic",
        TunnelExitCode::WorkerError => "worker_error",
    }
}

pub(crate) fn format_exit(code: TunnelExitCode, os_errno: Option<i32>) -> String {
    format_tagged_exit(exit_code_tag(code), os_errno)
}

fn format_tagged_exit(tag: &str, os_errno: Option<i32>) -> String {
    match os_errno {
        Some(os) => format!("{tag} os={os}"),
        None => tag.to_owned(),
    }
}

fn first_errno(error: &(dyn std::error::Error + 'static)) -> Option<i32> {
    std::iter::successors(Some(error), |e| e.source())
        .find_map(|e| e.downcast_ref::<io::Error>()?.raw_os_error())
}

/// Sample on the host's clock. Usage writes need only the slower session deadline.
pub fn sample_traffic(usage: bool) -> io::Result<()> {
    let e = opened()?;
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
pub fn await_tunnel_failure(last: u64) -> io::Result<String> {
    let e = opened()?;
    let mut rx = e.runtime.engine().subscribe_tunnel_state();
    e.runtime.handle().block_on(async {
        let state = rx
            .wait_for(|s| {
                matches!(s, TunnelState::Idle)
                    || matches!(s, TunnelState::Failed { epoch, .. } if *epoch > last)
            })
            .await
            .map_err(io::Error::other)?;
        match &*state {
            TunnelState::Failed {
                epoch,
                reason,
                code,
                os_errno,
            } => Ok(serde_json::json!({
                "epoch": epoch,
                "reason": reason,
                "code": exit_code_tag(*code),
                "os_errno": os_errno,
            })
            .to_string()),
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
/// sent as JSON. The error is a request that cannot be built, or a body past [`MAX_API_BODY`].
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
        reply(response).await
    })
}

/// The status and the body as text, up to [`MAX_API_BODY`].
async fn reply(response: axum::response::Response) -> Result<Reply, axum::Error> {
    let status = response.status().as_u16();
    let retry_after_secs = response
        .headers()
        .get(header::RETRY_AFTER)
        .and_then(|value| value.to_str().ok()?.parse().ok())
        .unwrap_or_default();
    let bytes = axum::body::to_bytes(response.into_body(), MAX_API_BODY).await?;
    let body = String::from_utf8_lossy(&bytes).into_owned();
    Ok(Reply {
        status,
        body,
        retry_after_secs,
    })
}

/// What [`stream_next`] gives.
#[derive(Debug)]
pub enum StreamItem {
    Event(sse::Event),
    /// honk refused the stream: its status and error envelope. The stream ends after it.
    Refused(Reply),
    /// The stream ended: honk closed it, its body failed, or the app closed it.
    End,
}

/// An open stream. `closed` and `waker` let [`stream_close`] wake a [`stream_next`] that waits.
struct Stream {
    closed: AtomicBool,
    waker: Mutex<Option<Waker>>,
    feed: Mutex<Feed>,
}

enum Feed {
    Refused(Reply),
    Open(Body, sse::Parser),
    Ended,
}

/// The open streams by handle; a handle is never reused.
static STREAMS: Mutex<BTreeMap<u64, Arc<Stream>>> = Mutex::new(BTreeMap::new());
static NEXT_STREAM: AtomicU64 = AtomicU64::new(1);

fn lock<T>(mutex: &Mutex<T>) -> MutexGuard<'_, T> {
    mutex.lock().unwrap_or_else(PoisonError::into_inner)
}

/// Opens honk's SSE stream at `path` (`/api/v1/events` or `/api/v1/logs`, with its query), after
/// `last_id` when given, and returns its handle. Before the engine is published, or when honk
/// refuses the stream, its one item is that refusal. The error is a request that cannot be built.
pub fn stream_open(path: &str, last_id: Option<&str>) -> Result<u64, axum::Error> {
    let feed = match ENGINE.get() {
        None => Feed::Refused(unavailable()),
        Some(e) => {
            let mut request = Request::get(path).header(header::ACCEPT, "text/event-stream");
            if let Some(id) = last_id {
                request = request.header("last-event-id", id);
            }
            let request = request.body(Body::empty()).map_err(axum::Error::new)?;
            let router = e.router.clone();
            e.runtime.handle().block_on(async move {
                let Ok(response) = router.oneshot(request).await;
                if response.status() == StatusCode::OK {
                    Ok(Feed::Open(response.into_body(), sse::Parser::default()))
                } else {
                    reply(response).await.map(Feed::Refused)
                }
            })?
        }
    };
    let handle = NEXT_STREAM.fetch_add(1, Relaxed);
    let stream = Stream {
        closed: AtomicBool::new(false),
        waker: Mutex::new(None),
        feed: Mutex::new(feed),
    };
    lock(&STREAMS).insert(handle, Arc::new(stream));
    Ok(handle)
}

/// Waits for the stream's next item, in order; after a refusal or the end, every call is the end.
/// One caller at a time; [`stream_close`] from another thread wakes it with the end.
pub fn stream_next(handle: u64) -> StreamItem {
    let Some(stream) = lock(&STREAMS).get(&handle).cloned() else {
        return StreamItem::End;
    };
    let mut feed = lock(&stream.feed);
    match std::mem::replace(&mut *feed, Feed::Ended) {
        Feed::Refused(reply) => StreamItem::Refused(reply),
        Feed::Ended => StreamItem::End,
        Feed::Open(mut body, mut parser) => {
            // A feed is open only once the engine is.
            let Some(e) = ENGINE.get() else {
                return StreamItem::End;
            };
            let poll = std::future::poll_fn(|cx| stream.poll_event(cx, &mut body, &mut parser));
            let next = e.runtime.handle().block_on(poll);
            match next {
                Some(event) => {
                    *feed = Feed::Open(body, parser);
                    StreamItem::Event(event)
                }
                None => StreamItem::End,
            }
        }
    }
}

/// Ends the stream and forgets its handle; a [`stream_next`] waiting on it returns the end first.
/// honk's subscription is gone when this returns. A handle already closed is ignored.
pub fn stream_close(handle: u64) {
    let stream = lock(&STREAMS).remove(&handle);
    if let Some(stream) = stream {
        stream.closed.store(true, SeqCst);
        if let Some(waker) = lock(&stream.waker).take() {
            waker.wake();
        }
        *lock(&stream.feed) = Feed::Ended;
    }
}

impl Stream {
    /// The next whole event of `body`; none once the stream is closed, the body ends or fails, or
    /// an event grows past [`MAX_SSE_EVENT`]. The waker goes in before `closed` is read, so a close
    /// either is seen here or wakes this poll.
    fn poll_event(
        &self,
        cx: &mut Context<'_>,
        body: &mut Body,
        parser: &mut sse::Parser,
    ) -> Poll<Option<sse::Event>> {
        *lock(&self.waker) = Some(cx.waker().clone());
        if self.closed.load(SeqCst) {
            return Poll::Ready(None);
        }
        loop {
            if let Some(event) = parser.next_event() {
                return Poll::Ready(Some(event));
            }
            if parser.pending() > MAX_SSE_EVENT {
                log::warn!("SSE event exceeded {MAX_SSE_EVENT} bytes; closing stream");
                return Poll::Ready(None);
            }
            match ready!(Pin::new(&mut *body).poll_frame(cx)) {
                Some(Ok(frame)) => {
                    if let Ok(data) = frame.into_data() {
                        parser.push(&data);
                    }
                }
                Some(Err(_)) | None => return Poll::Ready(None),
            }
        }
    }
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
        retry_after_secs: 0,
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
    crate::start_error::project(error).to_string()
}

#[cfg(test)]
#[path = "engine_tests.rs"]
mod tests;
