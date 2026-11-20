//! Present extension (port of `extensions/PresentExtension.java`) with the
//! frame pacer thread.

use std::sync::Arc;
use std::time::Duration;

use crate::conn::ClientInfo;
use crate::proto::{bad_match, Reader, Writer, XResult};
use crate::server::{now_ns, Inner, PendingIdle, PresentEvent, State};

pub const MAJOR_OPCODE: u8 = 153;
const FIRE_EARLY_NS: u64 = 700_000;

pub fn handle(
    st: &mut State,
    client: &Arc<ClientInfo>,
    opcode: u8,
    r: &mut Reader,
) -> XResult<()> {
    match opcode {
        0 => {
            let _ = r.skip(8);
            let mut w = Writer::with_capacity(st.req_be, 32);
            w.u8(1);
            w.u8(0);
            w.u16(0);
            w.u32(0);
            w.u32(1);
            w.u32(0);
            w.pad(16);
            st.reply(w.into_vec());
            Ok(())
        }
        1 => present_pixmap(st, r),
        3 => select_input(st, client, r),
        _ => Err(crate::proto::bad_implementation()),
    }
}

fn present_pixmap(st: &mut State, r: &mut Reader) -> XResult<()> {
    let window = r.u32()?;
    let pixmap = r.u32()?;
    let serial = r.u32()?;
    let _ = r.skip(8);
    let x_off = r.i16()? as i32;
    let y_off = r.i16()? as i32;
    let _ = r.skip(8);
    let idle_fence = r.u32()?;
    let _ = r.skip(r.remaining());

    if !st.windows.contains_key(&window) {
        return Err(crate::proto::bad_window(window));
    }
    if !st.pixmaps.contains_key(&pixmap) {
        return Err(crate::proto::bad_pixmap(pixmap));
    }
    let Some(w) = st.windows.get(&window) else { return Err(crate::proto::bad_window(window)) };
    let Some(content) = w.content else { return Err(bad_match()) };
    let Some(cd) = st.drawables.get(&content) else { return Err(bad_match()) };
    let content_depth = cd.depth;
    let Some(pd) = st.drawables.get(&pixmap) else { return Err(crate::proto::bad_pixmap(pixmap)) };
    let pixmap_depth = pd.depth;
    let compatible = content_depth == pixmap_depth
        || ((content_depth == 24 || content_depth == 32)
            && (pixmap_depth == 24 || pixmap_depth == 32));
    if !compatible {
        return Err(bad_match());
    }
    let (pw, ph, socket, is_ahb) = match &pd.mem {
        crate::drawable::Mem::Ahb(ahb) => (pd.width, pd.height, ahb.make_socket(), true),
        _ => (pd.width, pd.height, None, false),
    };
    if serial & 63 == 0 {
        crate::log::info(&format!(
            "present win={window} pix={pixmap} {pw}x{ph} ahb={is_ahb}"
        ));
    }

    let fps = st.fps_limit.min(10_000);
    let interval_us = if fps > 0 {
        (1_000_000u64 / fps.max(1) as u64).max(1)
    } else {
        1_000_000 / 60
    };
    let ust = now_ns() / 1000;
    let msc = ust / interval_us;

    if let Some((fd, peer)) = socket {
        st.pending.push(crate::server::Callback::WindowPresent {
            id: window,
            pixmap,
            fd,
            peer,
            width: pw,
            height: ph,
            x_off,
            y_off,
        });
        if let Some(w) = st.windows.get_mut(&window) {
            w.content_gpu = true;
            w.dirty_content = false;
        }
        st.send_present_complete(window, serial, 0, 1, ust, msc);
    } else if is_ahb {
        if let Some(w) = st.windows.get_mut(&window) {
            w.content_gpu = true;
            w.dirty_content = false;
        }
        st.send_present_complete(window, serial, 0, 1, ust, msc);
    } else {
        st.copy_between(
            pixmap,
            content,
            0,
            0,
            x_off,
            y_off,
            pw,
            ph,
            crate::gc::Function::Copy,
            None,
        );
        st.send_present_complete(window, serial, 0, 0, ust, msc);
    }
    schedule_idle(st, window, pixmap, serial, idle_fence);
    Ok(())
}

fn schedule_idle(st: &mut State, window: u32, pixmap: u32, serial: u32, idle_fence: u32) {
    let fps = st.fps_limit.min(10_000);
    let now = now_ns();
    if fps == 0 {
        st.send_present_idle(&PendingIdle {
            window,
            pixmap,
            serial,
            idle_fence,
            fire_ns: now,
        });
        return;
    }
    let frame_ns = 1_000_000_000u64 / fps.max(1) as u64;
    let next = match st.window_next_idle.get(&window).copied() {
        Some(n) if n <= now.saturating_sub(frame_ns) => now.saturating_add(frame_ns),
        Some(n) => n.saturating_add(frame_ns),
        None => now.saturating_add(frame_ns),
    };
    st.window_next_idle.insert(window, next);
    st.pending_idles.push(PendingIdle {
        window,
        pixmap,
        serial,
        idle_fence,
        fire_ns: next,
    });
    st.pacer_wake();
}

fn select_input(st: &mut State, client: &Arc<ClientInfo>, r: &mut Reader) -> XResult<()> {
    let event_id = r.u32()?;
    let window = r.u32()?;
    let mask = r.u32()?;
    if !st.windows.contains_key(&window) {
        return Err(crate::proto::bad_window(window));
    }
    match st.present_events.get(&event_id) {
        Some(e) => {
            if e.window != window || e.client != client.uid {
                return Err(bad_match());
            }
            if mask == 0 {
                st.present_events.remove(&event_id);
            } else {
                if let Some(e) = st.present_events.get_mut(&event_id) {
                    e.mask = mask;
                }
            }
        }
        None => {
            if mask != 0 {
                st.present_events.insert(event_id, PresentEvent {
                    window,
                    client: client.uid,
                    mask,
                });
            }
        }
    }
    Ok(())
}

pub fn run_pacer(inner: Arc<Inner>) {
    use std::sync::atomic::Ordering;
    while inner.running.load(Ordering::Relaxed) {
        let next = {
            let mut st = inner.lock_state();
            let now = now_ns();
            let mut due = Vec::new();
            st.pending_idles.retain(|p| {
                if p.fire_ns.saturating_sub(FIRE_EARLY_NS) <= now {
                    due.push(p.clone());
                    false
                } else {
                    true
                }
            });
            for p in &due {
                st.send_present_idle(p);
            }
            st.pending_idles.iter().map(|p| p.fire_ns).min()
        };
        let timeout = match next {
            Some(n) => Duration::from_nanos(n.saturating_sub(now_ns()).min(100_000_000)),
            None => Duration::from_millis(100),
        };
        let guard = match inner.pacer_mutex.lock() {
            Ok(g) => g,
            Err(e) => e.into_inner(),
        };
        let _ = inner.pacer_cv.wait_timeout(guard, timeout.max(Duration::from_micros(200)));
    }
}