//! MIT-SHM (port of `extensions/MITSHMExtension.java`), backed by `getShmFd`.

use std::sync::Arc;

use crate::conn::ClientInfo;
use crate::drawable::Drawable;
use crate::proto::{bad_alloc, bad_match, bad_value, Reader, Writer, XResult};
use crate::server::{ShmSegment, State};

pub fn handle(
    st: &mut State,
    client: &Arc<ClientInfo>,
    opcode: u8,
    r: &mut Reader,
) -> XResult<()> {
    match opcode {
        0 => query_version(st),
        1 => attach(st, client, r),
        2 => detach(st, r),
        3 => put_image(st, r),
        _ => Err(crate::proto::bad_implementation()),
    }
}

fn query_version(st: &mut State) -> XResult<()> {
    let mut w = Writer::with_capacity(st.req_be, 32);
    w.u8(1);
    w.u8(0);
    w.u16(0);
    w.u32(0);
    w.u16(1);
    w.u16(1);
    w.u16(0);
    w.u16(0);
    w.u8(0);
    w.pad(15);
    st.reply(w.into_vec());
    Ok(())
}

fn attach(st: &mut State, client: &Arc<ClientInfo>, r: &mut Reader) -> XResult<()> {
    let xid = r.u32()?;
    let shmid = r.i32()?;
    let _flags = r.u32()?;
    if let Some(old) = st.shm.remove(&xid) {
        old.unmap();
    }
    let fd = match st.bridge.as_ref() {
        Some(b) => b.get_shm_fd(shmid),
        None => -1,
    };
    if fd < 0 {
        return Err(crate::proto::XError::new(crate::proto::BAD_SHM_SEGMENT, shmid as u32));
    }
    let mut stat: libc::stat = unsafe { std::mem::zeroed() };
    if unsafe { libc::fstat(fd, &mut stat) } != 0 {
        return Err(crate::proto::XError::new(crate::proto::BAD_SHM_SEGMENT, shmid as u32));
    }
    let mut len = stat.st_size;
    if len <= 0 {
        let end = unsafe { libc::lseek(fd, 0, libc::SEEK_END) };
        if end > 0 {
            len = end;
        }
    }
    if len <= 0 {
        return Err(crate::proto::XError::new(crate::proto::BAD_SHM_SEGMENT, shmid as u32));
    }
    let len = len as usize;
    // The fd belongs to Java's SysVSharedMemory; only mmap it here.
    let ptr = unsafe {
        libc::mmap(
            std::ptr::null_mut(),
            len,
            libc::PROT_READ | libc::PROT_WRITE,
            libc::MAP_SHARED,
            fd,
            0,
        )
    };
    if ptr == libc::MAP_FAILED {
        return Err(bad_alloc());
    }
    st.shm.insert(xid, ShmSegment {
        ptr: ptr as *mut u8,
        len,
        owner: client.uid,
    });
    Ok(())
}

fn detach(st: &mut State, r: &mut Reader) -> XResult<()> {
    let xid = r.u32()?;
    if let Some(seg) = st.shm.remove(&xid) {
        seg.unmap();
    }
    Ok(())
}

fn put_image(st: &mut State, r: &mut Reader) -> XResult<()> {
    let drawable = r.u32()?;
    let gc_id = r.u32()?;
    let total_width = r.u16()? as i32;
    let _total_height = r.u16()?;
    let src_x = r.i16()? as i32;
    let src_y = r.i16()? as i32;
    let src_w = r.i16()? as i32;
    let src_h = r.i16()? as i32;
    let dst_x = r.i16()? as i32;
    let dst_y = r.i16()? as i32;
    let depth = r.u8()?;
    let _ = r.skip(3);
    let shmseg = r.u32()?;
    let _ = r.skip(4);
    if !st.drawables.contains_key(&drawable) {
        return Err(crate::proto::bad_drawable(drawable));
    }
    if !st.gcs.contains_key(&gc_id) {
        return Err(crate::proto::bad_gc(gc_id));
    }
    let seg = st
        .shm
        .get(&shmseg)
        .map(|s| (s.ptr, s.len))
        .ok_or_else(|| crate::proto::XError::new(crate::proto::BAD_SHM_SEGMENT, shmseg))?;
    if src_w <= 0 || src_h <= 0 || total_width <= 0 {
        return Err(bad_value(src_w));
    }
    if depth == 24 || depth == 32 {
        let end = (src_y.max(0) as i64 + src_h as i64)
            .saturating_mul(total_width as i64)
            .saturating_mul(4);
        if end > seg.1 as i64 {
            return Err(bad_match());
        }
    }
    let data = unsafe { std::slice::from_raw_parts(seg.0, seg.1) };
    let clip = st.gcs.get(&gc_id).and_then(|g| g.clip()).map(|s| s.to_vec());
    if let Some(d) = st.drawables.get_mut(&drawable) {
        d.draw_image(
            data,
            total_width,
            src_x,
            src_y,
            dst_x,
            dst_y,
            src_w,
            src_h,
            depth,
            clip.as_deref(),
        );
    }
    st.touch_window(drawable);
    Ok(())
}

/// Used by DRI3 to create a CPU-backed mapped pixmap.
pub fn mapped_drawable(
    st: &mut State,
    id: u32,
    window: u32,
    width: i32,
    height: i32,
    depth: u8,
    fd: i32,
    len: usize,
    offset: i64,
) -> XResult<()> {
    if width <= 0 || height <= 0 || len == 0 {
        unsafe { libc::close(fd) };
        return Err(bad_value(width));
    }
    if !st.windows.contains_key(&window) {
        unsafe { libc::close(fd) };
        return Err(crate::proto::bad_window(window));
    }
    if st.contains_resource_id(id) {
        unsafe { libc::close(fd) };
        return Err(crate::proto::bad_id(id));
    }
    let mem = match crate::drawable::MappedMem::map(fd, len, offset) {
        Some(m) => m,
        None => {
            unsafe { libc::close(fd) };
            return Err(bad_alloc());
        }
    };
    unsafe { libc::close(fd) };
    let visual = st
        .visuals
        .iter()
        .find(|v| v.depth == depth)
        .map(|v| v.id)
        .unwrap_or(st.root_visual);
    let d = Drawable {
        id,
        width,
        height,
        depth,
        visual,
        mem: crate::drawable::Mem::Mapped(mem),
        direct_scanout: false,
        cpu_drawn: false,
    };
    st.drawables.insert(id, d);
    st.pixmaps.insert(id, id);
    Ok(())
}