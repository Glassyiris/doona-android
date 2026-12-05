//! Count panics on embedded worker threads and publish a redacted crash file before unwinding.

use std::cell::OnceCell;
use std::sync::atomic::{AtomicU64, Ordering::Relaxed};
use std::sync::{Arc, Once};

thread_local! {
    static COUNT: OnceCell<Arc<AtomicU64>> = const { OnceCell::new() };
}

/// Counts the calling thread's panics in `count` from now on; for a runtime's `on_thread_start`.
pub(crate) fn count_on_this_thread(count: &Arc<AtomicU64>) {
    COUNT.with(|c| {
        let _ = c.set(Arc::clone(count));
    });
}

/// Installs, once per process, a hook that counts each panic of a counting thread, writes its
/// crash file (`diag/crash.rs`), then runs the hook installed before it.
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
            // A thread being torn down may have lost its slot; its panic is not counted.
            let _ = COUNT.try_with(|c| c.get().map(|count| count.fetch_add(1, Relaxed)));
            crate::diag::crash::on_panic(info);
            previous(info);
        }));
    });
}
