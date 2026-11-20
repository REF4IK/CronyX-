//! Minimal logcat bridge (no external crates).

#[cfg(target_os = "android")]
mod imp {
    use std::ffi::CString;

    #[link(name = "log")]
    extern "C" {
        fn __android_log_print(prio: i32, tag: *const u8, fmt: *const u8, ...) -> i32;
    }

    const TAG: &[u8] = b"x11rust\0";

    pub fn log(level: i32, msg: &str) {
        if let Ok(c) = CString::new(msg) {
            unsafe {
                __android_log_print(level, TAG.as_ptr(), b"%s\0".as_ptr(), c.as_ptr());
            }
        }
    }
}

#[cfg(not(target_os = "android"))]
mod imp {
    pub fn log(_level: i32, msg: &str) {
        eprintln!("x11rust: {msg}");
    }
}

pub fn info(msg: &str) {
    imp::log(4, msg);
}

pub fn warn(msg: &str) {
    imp::log(5, msg);
}

pub fn error(msg: &str) {
    imp::log(6, msg);
}