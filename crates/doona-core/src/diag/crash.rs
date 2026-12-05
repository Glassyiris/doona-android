//! Crash files. The panic hook (`panics.rs`) writes one per panic to the crash directory `open`
//! names (`noBackupFilesDir/crash`): where the panic happened, a message, and the stack as offsets
//! in the loaded objects, at most 64 KiB. The directory keeps the newest five; a process writes one
//! file per panic location, so a panic that repeats in every flow costs one write. Every thread's
//! panic goes there once `open` has named it, honk's runtime threads included; before that,
//! nothing is written.
//!
//! ARCH D21: a panic's payload and its thread's name come from wherever it happened, a
//! dependency's format string included, whose arguments the bridge cannot audit. A file holds
//! neither. Its message is `panic in <crate>::<module>` from the panic's source file; its location
//! is a file and line of this crate, or a dependency's name and version; its thread is one of
//! honk's named threads, or `other`.
//!
//! The hook minds its own safety. It writes into a buffer allocated when the directory is named
//! and copies nothing of the payload; it never logs, since a panic inside a logger that holds its
//! lock would wait on that lock forever; and it takes the stack, as offsets and before the crash
//! files, in `stack.rs`. A name is never taken twice: a new file's number is above every number a
//! crash file had and above the mark the app's clear saved. The app writes into the same directory
//! by the same rules and lists and clears it (`CrashFiles.kt`); both take the directory's lock
//! (`crash_dir.rs`).

use super::crash_dir::{self, DirLock, Listed, PANIC_WAIT, RETRY};
pub(crate) use super::crash_dir::{MAX_NUMBER, MIN_NUMBER};
use super::now_ms;
use super::place::{Module, Place, place, version_of};
use super::stack::Stack;
use std::cell::Cell;
use std::fmt;
use std::fs;
use std::hash::{DefaultHasher, Hash, Hasher};
use std::io::{self, ErrorKind, Read as _, Write as _};
use std::panic::{Location, PanicHookInfo};
use std::path::PathBuf;
use std::sync::atomic::{AtomicU64, Ordering::Relaxed};
use std::sync::{Mutex, MutexGuard, OnceLock, PoisonError, TryLockError};
use std::time::Instant;

pub(crate) const MAX_FILES: usize = 5;
pub(crate) const MAX_BYTES: usize = 64 * 1024;
/// The panic locations a process writes files for; past these it writes none.
const MAX_LOCATIONS: usize = 64;
/// A file being written is `<n>.part-core` (the app's `<n>.part-app`) and takes its name `<n>.txt`
/// once complete. The app does not list it: no crash file's name.
const PART: &str = ".part-core";
/// The names honk gives the threads it starts: its runtime's (`EmbeddedRuntime`) and the tunnel's
/// packet pump.
const THREADS: [&str; 2] = ["honk-embed", "honk-tun-pump"];

thread_local! {
    /// Whether this thread holds the crash files: a panic it raises meanwhile writes no file, as
    /// taking them again would wait forever.
    static HOLDING: Cell<bool> = const { Cell::new(false) };
}
/// The crash files of the process, from `open` on.
static FILES: OnceLock<Crashes> = OnceLock::new();

#[cfg(test)]
thread_local! {
    /// The unit tests' crash files for this thread, each test its own directory.
    static HERE: std::cell::OnceCell<std::sync::Weak<Crashes>> = const { std::cell::OnceCell::new() };
}

/// Sends every panic to the crash files in `dir` from now on; the first call wins. Before honk
/// starts a thread, so the hook sees its panics.
pub(crate) fn report_to(dir: PathBuf) {
    let _ = FILES.set(Crashes::new(dir));
}

/// Sends the calling thread's panics to `crashes`, for a unit test.
#[cfg(test)]
pub(super) fn report_here(crashes: &std::sync::Weak<Crashes>) {
    HERE.with(|h| {
        let _ = h.set(std::sync::Weak::clone(crashes));
    });
}

/// For the panic hook: writes the crash file, without logging.
pub(crate) fn on_panic(info: &PanicHookInfo<'_>) {
    #[cfg(test)]
    {
        let ((), n) = crate::testutil::alloc::allocated(|| on_panic_here(info));
        HOOK_ALLOCATED.with(|a| a.set(n));
    }
    #[cfg(not(test))]
    on_panic_here(info);
}

#[cfg(test)]
thread_local! {
    static HOOK_ALLOCATED: Cell<usize> = const { Cell::new(0) };
    static UNDER_LOCK: Cell<usize> = const { Cell::new(0) };
}

/// How often this thread walked or resolved its stack while it held crash files.
#[cfg(test)]
pub(super) fn stack_under_lock() -> usize {
    UNDER_LOCK.with(Cell::get)
}

#[cfg(test)]
pub(super) fn note_stack_work() {
    if HOLDING.try_with(Cell::get).unwrap_or(false) {
        let _ = UNDER_LOCK.try_with(|n| n.set(n.get() + 1));
    }
}

/// What the hook allocated for the calling thread's last panic.
#[cfg(test)]
pub(super) fn hook_allocated() -> usize {
    HOOK_ALLOCATED.with(Cell::get)
}

fn on_panic_here(info: &PanicHookInfo<'_>) {
    #[cfg(test)]
    {
        // A thread being torn down may have lost its slot.
        let here = HERE.try_with(|h| h.get().and_then(std::sync::Weak::upgrade));
        if let Some(crashes) = here.ok().flatten() {
            crashes.write(info);
            return;
        }
    }
    if let Some(crashes) = FILES.get() {
        crashes.write(info);
    }
}

/// A crash directory's files.
pub(crate) struct Crashes {
    dir: PathBuf,
    /// The locations this process wrote a file for, or gave up on.
    written: Locations,
    /// Held while a file is written, published and the oldest removed: two panics at once leave
    /// five files.
    files: Mutex<Files>,
    /// A full disk for the tests: a write past this many bytes fails; 0 for none.
    #[cfg(test)]
    pub(super) full_after: std::sync::atomic::AtomicUsize,
    /// The time names are taken from, for the tests; 0 for the clock.
    #[cfg(test)]
    pub(super) clock: std::sync::atomic::AtomicU64,
    /// A file that will not go, for the tests: trimming fails.
    #[cfg(test)]
    pub(super) stuck: std::sync::atomic::AtomicBool,
}

struct Files {
    /// The text of the file being written, allocated with the files.
    text: String,
    /// The highest number a crash file had here, published or found, or in the mark the app's
    /// clear saves, read again each time. A new file's number is above it, so a name is never
    /// taken twice.
    mark: Option<u64>,
}

impl Crashes {
    pub fn new(dir: PathBuf) -> Crashes {
        Crashes {
            dir,
            written: Locations([const { AtomicU64::new(0) }; MAX_LOCATIONS]),
            files: Mutex::new(Files {
                text: String::with_capacity(MAX_BYTES),
                mark: None,
            }),
            #[cfg(test)]
            full_after: std::sync::atomic::AtomicUsize::new(0),
            #[cfg(test)]
            clock: std::sync::atomic::AtomicU64::new(0),
            #[cfg(test)]
            stuck: std::sync::atomic::AtomicBool::new(false),
        }
    }

    /// Writes the panic's file, unless this process wrote one for its location. A location
    /// counts as written once its file is published: a write that failed is tried again. Waits
    /// for the files and the directory until [`PANIC_WAIT`] has passed, then gives up; a location
    /// given up on counts as written too, as a panic repeated in every flow would wait each time.
    pub(crate) fn write(&self, info: &PanicHookInfo<'_>) {
        let until = Some(Instant::now() + PANIC_WAIT);
        let key = info.location().map_or(1, |at| {
            let mut h = DefaultHasher::new();
            (at.file(), at.line(), at.column()).hash(&mut h);
            h.finish().max(1)
        });
        // A thread that panicked holding the files writes none: taking them again would wait.
        if self.written.has(key) || HOLDING.try_with(Cell::get).unwrap_or(false) {
            return;
        }
        // Taken before the files are (`stack.rs`); the location is checked again after, as
        // another thread may have written it meanwhile.
        let (stack, thread) = (Stack::capture(), thread());
        let mut files = match self.hold(until) {
            Ok(Some(files)) => files,
            Ok(None) => return,
            Err(_) => {
                self.written.add(key);
                return;
            }
        };
        if self.written.has(key) {
            return;
        }
        let Files { text, mark } = &mut *files.0;
        text.clear();
        let _ = describe(&mut Bounded(text), info, thread, &stack);
        match self.publish(text, mark, until) {
            Ok(_) => self.written.add(key),
            Err(e) if e.kind() == ErrorKind::TimedOut => self.written.add(key),
            Err(_) => {}
        }
    }

    /// Publishes `text` as the newest file, as the hook does, but waits for the directory as long
    /// as another holds it.
    #[cfg(test)]
    pub(super) fn save(&self, text: &str) -> io::Result<String> {
        let mut files = self.hold(None)?.ok_or(ErrorKind::WouldBlock)?;
        self.publish(text, &mut files.0.mark, None)
    }

    /// The crash files present, oldest first; an empty file is none.
    #[cfg(test)]
    pub(super) fn list(&self) -> Vec<CrashFile> {
        let mut listed = crash_dir::scan(&self.dir).unwrap_or_default();
        listed.retain(|(.., bytes)| *bytes > 0);
        let listed = listed.into_iter();
        listed
            .map(|(_, name, bytes)| CrashFile { name, bytes })
            .collect()
    }

    /// Runs `f` holding the files, as a write does.
    #[cfg(test)]
    pub(super) fn holding(&self, f: impl FnOnce()) {
        let _files = self.hold(None);
        f();
    }

    /// The files, unless this thread holds them already, as when it panicked holding them (none).
    /// With `until`, waits for another thread to let go of them only until then (`TimedOut`).
    fn hold(&self, until: Option<Instant>) -> io::Result<Option<Held<'_>>> {
        if HOLDING.try_with(Cell::get).unwrap_or(false) {
            return Ok(None);
        }
        let files = match until {
            None => self.files.lock().unwrap_or_else(PoisonError::into_inner),
            Some(until) => loop {
                match self.files.try_lock() {
                    Ok(files) => break files,
                    Err(TryLockError::Poisoned(files)) => break files.into_inner(),
                    Err(_) if Instant::now() < until => std::thread::sleep(RETRY),
                    Err(_) => return Err(ErrorKind::TimedOut.into()),
                }
            },
        };
        let _ = HOLDING.try_with(|h| h.set(true));
        Ok(Some(Held(files)))
    }

    /// Under the directory's lock, waited for until `until`: writes `text` to `<n>`[`PART`] until
    /// it is on disk, removes the oldest files so that five remain with it, and renames it
    /// `<n>.txt`; on a failure, removes the part. Then the placeholders go, which the new name is
    /// above. The number is one past `mark`, which [`Crashes::listed`] raises to every name
    /// present and the saved mark, or the time if later, and at least [`MIN_NUMBER`]: a clock set
    /// back cannot give an earlier name. Caller holds `files`.
    fn publish(
        &self,
        text: &str,
        mark: &mut Option<u64>,
        until: Option<Instant>,
    ) -> io::Result<String> {
        let _lock = DirLock::take(&self.dir, until)?;
        let (present, placeholders) = self.listed(mark)?;
        let at = mark.unwrap_or_default().saturating_add(1);
        let at = at.max(self.now()).max(MIN_NUMBER);
        if at > MAX_NUMBER {
            return Err(ErrorKind::InvalidData.into());
        }
        let (part, name) = (self.dir.join(format!("{at}{PART}")), format!("{at}.txt"));
        let published = self.put(&part, text.as_bytes()).and_then(|()| {
            self.trim(&present, MAX_FILES - 1)?;
            fs::rename(&part, self.dir.join(&name))
        });
        published.inspect_err(|_| drop(fs::remove_file(&part)))?;
        *mark = Some(at);
        crash_dir::discard(&self.dir, &placeholders);
        Ok(name)
    }

    /// Removes the oldest of `present` until `keep` remain. A file that will not go is an error:
    /// a write would publish a sixth, a listing would hold six.
    fn trim(&self, present: &[Listed], keep: usize) -> io::Result<()> {
        let over = present.len().saturating_sub(keep);
        for (_, gone, _) in &present[..over] {
            #[cfg(test)]
            if self.stuck.load(std::sync::atomic::Ordering::Relaxed) {
                return Err(ErrorKind::PermissionDenied.into());
            }
            match fs::remove_file(self.dir.join(gone)) {
                Err(e) if e.kind() != ErrorKind::NotFound => return Err(e),
                _ => {}
            }
        }
        Ok(())
    }

    /// Under the directory's lock: the crash files, oldest first, and the empty placeholders of
    /// earlier versions, with `mark` raised to every number named, theirs included, and to the
    /// mark a clear saved, which another core may have saved meanwhile. A mark or directory that
    /// cannot be read is an error: the mark could come out too low.
    fn listed(&self, mark: &mut Option<u64>) -> io::Result<(Vec<Listed>, Vec<Listed>)> {
        let saved = crash_dir::saved_mark(&self.dir)?;
        let named = crash_dir::scan(&self.dir)?;
        let newest = named.last().map_or(0, |(at, ..)| *at);
        *mark = Some(mark.unwrap_or_default().max(saved).max(newest));
        Ok(named.into_iter().partition(|(.., bytes)| *bytes > 0))
    }

    fn now(&self) -> u64 {
        #[cfg(test)]
        match self.clock.load(std::sync::atomic::Ordering::Relaxed) {
            0 => {}
            set => return set,
        }
        u64::try_from(now_ms()).unwrap_or(0)
    }

    /// Writes `bytes` to the file at `path`, created or emptied, and waits until they are on disk.
    fn put(&self, path: &std::path::Path, bytes: &[u8]) -> io::Result<()> {
        let mut file = fs::File::create(path)?;
        #[cfg(test)]
        match self.full_after.load(std::sync::atomic::Ordering::Relaxed) {
            n if n > 0 && bytes.len() > n => {
                file.write_all(&bytes[..n])?;
                return Err(ErrorKind::StorageFull.into());
            }
            _ => {}
        }
        file.write_all(bytes)?;
        file.sync_data()
    }
}

/// A crash file as the tests list it.
#[cfg(test)]
#[derive(Debug)]
pub(super) struct CrashFile {
    pub name: String,
    pub bytes: u64,
}

/// The crash files, held by this thread.
struct Held<'a>(MutexGuard<'a, Files>);

impl Drop for Held<'_> {
    fn drop(&mut self) {
        let _ = HOLDING.try_with(|h| h.set(false));
    }
}

/// The locations a process wrote a file for or gave up on, by a hash other than 0, which marks a
/// free slot. Without a lock: a panic notes its location whatever another thread holds.
struct Locations([AtomicU64; MAX_LOCATIONS]);

impl Locations {
    /// Whether a panic at `key` writes no file: one was written for it, or for as many locations
    /// as a process may have.
    fn has(&self, key: u64) -> bool {
        let mut full = true;
        for slot in &self.0 {
            match slot.load(Relaxed) {
                0 => full = false,
                held if held == key => return true,
                _ => {}
            }
        }
        full
    }

    fn add(&self, key: u64) {
        for slot in &self.0 {
            match slot.compare_exchange(0, key, Relaxed, Relaxed) {
                Ok(_) => return,
                Err(held) if held == key => return,
                Err(_) => {}
            }
        }
    }
}

/// Text that fits in the string's room up to [`MAX_BYTES`]; the rest is dropped.
pub(super) struct Bounded<'a>(pub &'a mut String);

impl fmt::Write for Bounded<'_> {
    fn write_str(&mut self, s: &str) -> fmt::Result {
        let room = MAX_BYTES.saturating_sub(self.0.len());
        if s.len() <= room {
            self.0.push_str(s);
            return Ok(());
        }
        let end = (0..=room)
            .rev()
            .find(|&i| s.is_char_boundary(i))
            .unwrap_or(0);
        self.0.push_str(&s[..end]);
        Err(fmt::Error)
    }
}

/// A crash file's text: `key: value` lines, a blank line, then the frames, as the app writes its
/// own (`CrashFiles.kt`).
fn describe(
    w: &mut impl fmt::Write,
    info: &PanicHookInfo<'_>,
    thread: &str,
    stack: &Stack,
) -> fmt::Result {
    writeln!(w, "source: core")?;
    writeln!(w, "atEpochMs: {}", now_ms())?;
    let (arch, os) = (std::env::consts::ARCH, std::env::consts::OS);
    let version = env!("CARGO_PKG_VERSION");
    writeln!(
        w,
        "version: {version} {} {arch}-{os}",
        if cfg!(debug_assertions) {
            "debug"
        } else {
            "release"
        }
    )?;
    writeln!(w, "thread: {thread}")?;
    let place = info
        .location()
        .map_or(Place::Unknown, |at| place(at.file()));
    w.write_str("location: ")?;
    location(w, &place, info.location())?;
    w.write_str("\nmessage: ")?;
    write!(w, "panic in {}", Module(&place))?;
    write!(w, "\n\nbacktrace:\n{stack}")
}

/// `src/<file>.rs:<line>:<column>` in this crate, a dependency's name and version, or `unknown`.
fn location(w: &mut impl fmt::Write, place: &Place<'_>, at: Option<&Location<'_>>) -> fmt::Result {
    match (place, at) {
        (Place::Ours { file, .. }, Some(at)) => write!(w, "{file}:{}:{}", at.line(), at.column()),
        (Place::Theirs { dir, .. }, _) => match version_of(dir) {
            (name, Some(version)) => write!(w, "{name} {version}"),
            (name, None) => w.write_str(name),
        },
        _ => w.write_str("unknown"),
    }
}

/// The calling thread's name when honk named it, else `other`: another thread's name may be
/// anything.
fn thread() -> &'static str {
    let mut name = [0_u8; 16];
    let read = fs::File::open("/proc/thread-self/comm").and_then(|mut f| f.read(&mut name));
    let name = name.get(..read.unwrap_or(0)).unwrap_or_default();
    let name = name.strip_suffix(b"\n").unwrap_or(name);
    THREADS
        .into_iter()
        .find(|t| t.as_bytes() == name)
        .unwrap_or("other")
}
