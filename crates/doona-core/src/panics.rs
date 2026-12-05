//! Publish a redacted crash file before unwinding.

use std::sync::Once;

/// Installs a process-wide crash hook, then chains to the previous hook.
///
/// In the app that hook is `jni.rs`'s, which does nothing: jni.rs installs it just before the
/// first core, each copy of std keeps its own hook, so no other library in the app can put one
/// under this, and no dependency linked into the library sets a hook. A Rust program that links
/// the core as a library keeps whatever hook it set before, and the risk that it logs: the unit
/// and integration tests need std's default hook to print a failed assertion.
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
