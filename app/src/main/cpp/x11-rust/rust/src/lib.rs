//! Native X11 server for Winlator (port of `com.winlator.cmod.xserver`).
//!
//! The server owns the AF_UNIX socket, all X11 protocol state and draws into
//! CPU framebuffers. The Android side only mirrors windows for rendering and
//! forwards input; see `CONTRACT.md`.

pub mod atoms;
pub mod bridge;
pub mod conn;
pub mod drawable;
pub mod events;
pub mod ext;
pub mod gc;
pub mod input;
pub mod log;
pub mod proto;
pub mod server;
pub mod window;

mod requests;