//! DRI3 (port of `extensions/DRI3Extension.java`).
//!
//! AHB pixmaps keep the received socket fd opaque; pixels are never touched in
//! Rust. Present gives Java a duplicate of that socket per frame.

use std::sync::Arc;

use crate::conn::ClientInfo;
use crate::drawable::{Drawable, Mem};
use crate::proto::{bad_alloc, bad_value, Reader, Writer, XResult};
use crate::server::State;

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
        1 => {
            let drawable = r.u32()?;
            let _ = r.u32()?;
            if !st.drawables.contains_key(&drawable) {
                return Err(crate::proto::bad_drawable(drawable));
            }
            let mut w = Writer::with_capacity(st.req_be, 32);
            w.u8(1);
            w.u8(0);
            w.u16(0);
            w.u32(0);
            w.pad(24);
            st.reply(w.into_vec());
            Ok(())
        }
        2 => pixmap_from_buffer(st, client, r),
        7 => pixmap_from_buffers(st, client, r),
        _ => Err(crate::proto::bad_implementation()),
    }
}

fn pixmap_from_buffer(st: &mut State, client: &Arc<ClientInfo>, r: &mut Reader) -> XResult<()> {
    let pixmap = r.u32()?;
    let window = r.u32()?;
    let size = r.u32()? as usize;
    let width = r.u16()? as i32;
    let height = r.u16()? as i32;
    let stride = r.u16()? as i32;
    let depth = r.u8()?;
    let _ = r.u8()?;
    let fd = client.take_ancillary();
    if fd < 0 {
        return Err(bad_alloc());
    }
    if stride < 4 || height <= 0 {
        unsafe { libc::close(fd) };
        return Err(bad_value(stride));
    }
    let total_width = stride / 4;
    let need = (stride as usize).saturating_mul(height as usize);
    if size > 0 && size < need {
        unsafe { libc::close(fd) };
        return Err(bad_value(stride));
    }
    let len = if size > 0 { size } else { need };
    let depth = if depth == 24 || depth == 32 { depth } else { st.screen_depth };
    let _ = width;
    crate::ext::mitshm::mapped_drawable(st, pixmap, window, total_width, height, depth, fd, len, 0)?;
    st.register_resource(client.uid, crate::server::Resource::Pixmap(pixmap));
    Ok(())
}

fn pixmap_from_buffers(st: &mut State, client: &Arc<ClientInfo>, r: &mut Reader) -> XResult<()> {
    let pixmap = r.u32()?;
    let window = r.u32()?;
    if !st.windows.contains_key(&window) {
        return Err(crate::proto::bad_window(window));
    }
    let _ = r.u32()?;
    let width = r.u16()? as i32;
    let height = r.u16()? as i32;
    let stride = r.i32()?;
    let offset = r.i32()?;
    let _ = r.skip(24);
    let depth = r.u8()?;
    let _ = r.skip(3);
    let modifiers = r.u64()?;
    let fd = client.take_ancillary();
    if fd < 0 {
        return Err(bad_alloc());
    }
    if st.contains_resource_id(pixmap) {
        unsafe { libc::close(fd) };
        return Err(crate::proto::bad_id(pixmap));
    }
    if width <= 0 || height <= 0 {
        unsafe { libc::close(fd) };
        return Err(bad_value(width));
    }
    match modifiers {
        1255 | 1256 => {
            let depth = if depth == 24 || depth == 32 { depth } else { st.screen_depth };
            let ahb = crate::drawable::AhbMem::from_socket(fd);
            let visual = st
                .visuals
                .iter()
                .find(|v| v.depth == depth)
                .map(|v| v.id)
                .unwrap_or(st.root_visual);
            let d = Drawable {
                id: pixmap,
                width,
                height,
                depth,
                visual,
                mem: Mem::Ahb(ahb),
                direct_scanout: true,
                cpu_drawn: false,
            };
            st.drawables.insert(pixmap, d);
            st.pixmaps.insert(pixmap, pixmap);
            st.register_resource(client.uid, crate::server::Resource::Pixmap(pixmap));
            Ok(())
        }
        1274 => {
            if stride < 4 || height <= 0 {
                unsafe { libc::close(fd) };
                return Err(bad_value(stride));
            }
            let len = (stride as usize).saturating_mul(height as usize);
            let depth = if depth == 24 || depth == 32 { depth } else { st.screen_depth };
            crate::ext::mitshm::mapped_drawable(
                st,
                pixmap,
                window,
                stride / 4,
                height,
                depth,
                fd,
                len,
                offset as i64,
            )?;
            st.register_resource(client.uid, crate::server::Resource::Pixmap(pixmap));
            Ok(())
        }
        _ => {
            unsafe { libc::close(fd) };
            Ok(())
        }
    }
}