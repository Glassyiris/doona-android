//! The crash hook must not re-enter a logger that might already hold its own lock.
use std::cell::Cell;
use std::sync::Once;
thread_local! { static COUNT: Cell<usize> = const { Cell::new(0) }; }
struct Counter;
impl log::Log for Counter {
    fn enabled(&self, _: &log::Metadata<'_>) -> bool {
        true
    }
    fn log(&self, _: &log::Record<'_>) {
        let _ = COUNT.try_with(|c| c.set(c.get() + 1));
    }
    fn flush(&self) {}
}
pub fn logged<T>(f: impl FnOnce() -> T) -> (T, usize) {
    static INIT: Once = Once::new();
    INIT.call_once(|| {
        log::set_logger(&Counter).unwrap();
        log::set_max_level(log::LevelFilter::Trace);
    });
    let before = COUNT.with(Cell::get);
    (f(), COUNT.with(Cell::get) - before)
}
