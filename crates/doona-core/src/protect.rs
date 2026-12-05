use honk_outbound::util::SocketProtector;
use jni::JValue;
use jni::objects::JObject;
use jni::refs::Global;
use jni::{Env, JavaVM, errors, jni_sig, jni_str};
use std::io;
use std::os::fd::RawFd;
use std::sync::Weak;

// In-flight callbacks may finish; the engine cannot retain the service after its capture exits.
pub(crate) struct BorrowedProtector(pub Weak<dyn SocketProtector>);

impl SocketProtector for BorrowedProtector {
    fn protect(&self, fd: RawFd) -> io::Result<()> {
        self.0
            .upgrade()
            .ok_or(io::ErrorKind::PermissionDenied)?
            .protect(fd)
    }
}

pub(crate) struct JavaProtector {
    vm: JavaVM,
    service: Global<JObject<'static>>,
}

impl JavaProtector {
    pub fn new(env: &Env, service: JObject) -> errors::Result<Self> {
        Ok(Self {
            vm: env.get_java_vm()?,
            service: env.new_global_ref(service)?,
        })
    }
}

impl SocketProtector for JavaProtector {
    fn protect(&self, fd: RawFd) -> io::Result<()> {
        let allowed: errors::Result<bool> = self.vm.attach_current_thread(|env| {
            let answer = env
                .call_method(
                    &self.service,
                    jni_str!("protect"),
                    jni_sig!("(I)Z"),
                    &[JValue::Int(fd)],
                )
                .and_then(|v| v.z());
            if env.exception_check() {
                env.exception_clear();
                return Ok(false);
            }
            answer
        });
        if matches!(allowed, Ok(true)) {
            Ok(())
        } else {
            Err(io::ErrorKind::PermissionDenied.into())
        }
    }
}
