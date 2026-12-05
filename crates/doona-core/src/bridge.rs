use crate::capture::Capture;
use crate::diag::crash::{self, Crashes};
use crate::{Result, panics};
use honk_core::embed::{EmbedOptions, EmbeddedRuntime, ThreadHooks};
use std::net::SocketAddr;
use std::path::PathBuf;
use std::sync::atomic::AtomicU64;
use std::sync::{Arc, Mutex, OnceLock};

#[derive(Default)]
pub(crate) struct Host {
    core: OnceLock<Bridge>,
    opening: Mutex<()>,
}

impl Host {
    pub fn open(&self, options: impl FnOnce() -> Result<EmbedOptions>) -> Result<&Bridge> {
        if let Some(core) = self.core.get() {
            return Ok(core);
        }
        let _first = self.opening.lock().unwrap_or_else(|p| p.into_inner());
        if let Some(core) = self.core.get() {
            return Ok(core);
        }
        let bridge = Bridge::open(options()?)?;
        Ok(self.core.get_or_init(|| bridge))
    }

    pub fn get(&self) -> Result<&Bridge> {
        self.core.get().ok_or_else(|| "core is not open".into())
    }
}

pub(crate) fn options(
    dir: String,
    config: String,
    workers: i32,
    dns: &str,
) -> Result<EmbedOptions> {
    let mut options = EmbedOptions::new(PathBuf::from(dir), PathBuf::from(config));
    options.worker_threads = workers.try_into()?;
    options.fallback_dns = servers(dns)?;
    Ok(options)
}

pub(crate) fn servers(json: &str) -> Result<Vec<SocketAddr>> {
    Ok(serde_json::from_str(json)?)
}

pub(crate) struct Bridge {
    pub runtime: EmbeddedRuntime,
    pub opened: &'static str,
    pub capture: Capture,
}

impl Bridge {
    fn open(mut options: EmbedOptions) -> Result<Self> {
        options.logging.log_file = None;
        let crashes = Arc::new(Crashes::new(options.data_dir.join(crash::DIR)));
        let worker_crashes = crashes.clone();
        let panics = Arc::new(AtomicU64::new(0));
        options.thread_hooks = ThreadHooks {
            on_start: Some(Arc::new(move || {
                panics::count_on_this_thread(&panics);
                crash::report_here(&worker_crashes);
            })),
            on_stop: None,
        };
        panics::install();
        let runtime = EmbeddedRuntime::open(options)?;
        crash::report_otherwise(&crashes);
        // The pinned engine exposes recovery via state(), not its private startup diagnostic.
        // Recovery specifically means the active head failed admission but a repair revision exists.
        let opened = match runtime.handle().block_on(runtime.engine().state()) {
            "recovery" => {
                r#"{"mode":"recovery","error":{"code":"invalid_active_revision","message":"The active configuration could not be loaded. Activate a valid revision."}}"#
            }
            _ => r#"{"mode":"live"}"#,
        };
        Ok(Self {
            runtime,
            opened,
            capture: Capture::default(),
        })
    }

    pub fn network_changed(&self, dns: &str) -> Result<()> {
        Ok(self
            .runtime
            .handle()
            .block_on(self.runtime.engine().network_changed(servers(dns)?))?)
    }

    pub fn sample(&self, include_usage: bool) -> Result<()> {
        let engine = self.runtime.engine();
        self.runtime.handle().block_on(async {
            engine.sample_traffic_now().await?;
            if include_usage {
                engine.sample_usage_now().await?;
            }
            Ok(())
        })
    }
}
