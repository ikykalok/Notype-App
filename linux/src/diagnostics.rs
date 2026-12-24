//! Opt-in diagnostics on stderr, enabled by `NOTYPE_DEBUG=1`. Lines describe events,
//! identifiers and states only. Never pass audio, transcripts, field or clipboard
//! contents, window titles, restore tokens or credentials.
use std::sync::OnceLock;
use std::time::Instant;

pub fn enabled() -> bool {
    static ENABLED: OnceLock<bool> = OnceLock::new();
    *ENABLED.get_or_init(|| std::env::var_os("NOTYPE_DEBUG").is_some_and(|v| v == "1"))
}
pub fn elapsed_ms() -> u128 {
    static START: OnceLock<Instant> = OnceLock::new();
    START.get_or_init(Instant::now).elapsed().as_millis()
}
#[macro_export]
macro_rules! diag {
    ($area:literal, $($arg:tt)*) => {
        if $crate::diagnostics::enabled() {
            eprintln!("notype[{:>8}ms] {}: {}", $crate::diagnostics::elapsed_ms(), $area, format_args!($($arg)*));
        }
    };
}
