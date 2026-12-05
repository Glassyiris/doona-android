//! The process's panic hook: every thread's panic, honk's runtime threads included, writes its
//! crash file (`diag/crash.rs`) wherever it is caught.

use std::sync::Once;

/// Installs, once per process, a hook that writes each panic's crash file, then runs the hook
/// installed before it.
///
/// In the app that hook is `jni.rs`'s, which does nothing: jni.rs installs it just before the
/// first `open`, each copy of std keeps its own hook, so no other library in the app can put one
/// under this, and no dependency linked into the library sets a hook. A Rust program that links
/// the bridge as a library keeps whatever hook it set before, and the risk that it logs: the
/// tests need std's default hook to print a failed assertion.
pub(crate) fn install() {
    static ONCE: Once = Once::new();
    ONCE.call_once(|| {
        let previous = std::panic::take_hook();
        std::panic::set_hook(Box::new(move |info| {
            crate::diag::crash::on_panic(info);
            previous(info);
        }));
    });
}
