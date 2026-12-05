use crate::Result;
use crate::bridge::Bridge;
use crate::protect::BorrowedProtector;
use honk_core::embed::{TunnelConfig, TunnelState};
use honk_outbound::util::SocketProtector;
use std::net::SocketAddr;
use std::os::fd::BorrowedFd;
use std::sync::{Arc, Mutex, MutexGuard};
use tokio::task::JoinHandle;

#[derive(Default)]
pub(crate) struct Capture {
    // Serializes start/stop only. No failure waiter ever holds this lock.
    owner: Mutex<Option<JoinHandle<()>>>,
    #[cfg(feature = "fault-hook")]
    fault: tokio::sync::watch::Sender<Option<u64>>,
}

#[derive(serde::Serialize)]
struct Failure<'a> {
    epoch: u64,
    reason: &'a str,
}

impl Capture {
    fn lock(&self) -> MutexGuard<'_, Option<JoinHandle<()>>> {
        self.owner.lock().unwrap_or_else(|e| e.into_inner())
    }
}

impl Bridge {
    pub fn start(
        &self,
        tun: BorrowedFd<'_>,
        mtu: u16,
        dns: Vec<SocketAddr>,
        protector: Arc<dyn SocketProtector>,
    ) -> Result<()> {
        let cfg = TunnelConfig {
            tun_fd: tun.try_clone_to_owned()?,
            mtu,
            fallback_dns: dns,
            protector: Arc::new(BorrowedProtector(Arc::downgrade(&protector))),
        };
        let mut owner = self.capture.lock();
        let engine = self.runtime.engine();
        let mut state = engine.subscribe_tunnel_state();
        self.runtime.handle().block_on(engine.start_tunnel(cfg))?;
        #[cfg(feature = "fault-hook")]
        self.capture.fault.send_replace(None);
        let tracking = engine.enable_connection_tracking();
        // Even with no Java waiter, a failed epoch drops both the guard and the Java reference.
        *owner = Some(self.runtime.handle().spawn(async move {
            let _ = state
                .wait_for(|s| !matches!(s, TunnelState::Running { .. }))
                .await;
            drop((tracking, protector));
        }));
        Ok(())
    }

    pub fn stop(&self) -> Result<()> {
        let mut owner = self.capture.lock();
        #[cfg(feature = "fault-hook")]
        self.capture.fault.send_replace(None);
        self.stop_locked(&mut owner)
    }

    fn stop_locked(&self, owner: &mut Option<JoinHandle<()>>) -> Result<()> {
        let handle = self.runtime.handle();
        let engine = self.runtime.engine();
        let failed = matches!(
            *engine.subscribe_tunnel_state().borrow(),
            TunnelState::Failed { .. }
        );
        let stopped = handle.block_on(engine.stop_tunnel());
        if let Some(task) = owner.take() {
            handle.block_on(task)?;
        }
        // A failed worker's join repeats its already-reported I/O error even after reclamation.
        // The host must not kill the process for that error, but must not acknowledge a lost plane.
        if stopped.is_err() && failed && handle.block_on(engine.state()) == "standby" {
            return Ok(());
        }
        Ok(stopped?)
    }

    pub fn await_failure(&self, last_epoch: i64) -> Result<String> {
        let mut state = self.runtime.engine().subscribe_tunnel_state();
        #[cfg(feature = "fault-hook")]
        let mut fault = self.capture.fault.subscribe();
        let last = u64::try_from(last_epoch).unwrap_or(0);
        self.runtime.handle().block_on(async {
            loop {
                let current = state.borrow_and_update().clone();
                #[cfg(feature = "fault-hook")]
                if let Some(epoch) = *fault.borrow_and_update()
                    && epoch > last
                {
                    return Ok(serde_json::to_string(&Failure {
                        epoch,
                        reason: "debugFault",
                    })?);
                }
                match current {
                    TunnelState::Idle => return Ok(String::new()),
                    TunnelState::Failed { epoch, reason } if epoch > last => {
                        return Ok(serde_json::to_string(&Failure {
                            epoch,
                            reason: &reason,
                        })?);
                    }
                    _ => {}
                }
                #[cfg(feature = "fault-hook")]
                tokio::select! { r = state.changed() => r?, r = fault.changed() => r? }
                #[cfg(not(feature = "fault-hook"))]
                state.changed().await?;
            }
        })
    }

    #[cfg(feature = "fault-hook")]
    pub fn debug_fault(&self) -> Result<()> {
        let mut owner = self.capture.lock();
        let state = self.runtime.engine().subscribe_tunnel_state();
        if let TunnelState::Running { epoch } = *state.borrow() {
            self.capture.fault.send_replace(Some(epoch));
        } else {
            return Err("no running tunnel".into());
        }
        self.stop_locked(&mut owner)
    }
}
