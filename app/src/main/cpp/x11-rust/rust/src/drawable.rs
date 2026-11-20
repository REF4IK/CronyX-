//! CPU drawables (windows/pixmaps/cursors) in X11 depth 24/32 layout.
//!
//! Pixel word is 0x00RRGGBB, little-endian, so bytes are B,G,R,A and stride is
//! width*4. This matches VK_FORMAT_B8G8R8A8_UNORM used by the renderer.

use crate::gc::Function;

#[derive(Clone, Copy, Debug)]
pub struct ClipRect {
    pub x: i32,
    pub y: i32,
    pub w: i32,
    pub h: i32,
}

pub struct MappedMem {
    ptr: *mut u8,
    len: usize,
}

// Owned mmap region; only accessed while the server lock is held.
unsafe impl Send for MappedMem {}

impl MappedMem {
    pub fn map(fd: i32, len: usize, offset: i64) -> Option<Self> {
        if len == 0 || fd < 0 || len > 512 * 1024 * 1024 || offset < 0 {
            return None;
        }
        let mut stat: libc::stat = unsafe { std::mem::zeroed() };
        if unsafe { libc::fstat(fd, &mut stat) } == 0 && stat.st_size > 0 {
            if (offset as i128) + (len as i128) > stat.st_size as i128 {
                return None;
            }
        }
        let ptr = unsafe {
            libc::mmap(
                std::ptr::null_mut(),
                len,
                libc::PROT_READ | libc::PROT_WRITE,
                libc::MAP_SHARED,
                fd,
                offset as libc::off_t,
            )
        };
        if ptr == libc::MAP_FAILED {
            None
        } else {
            Some(Self {
                ptr: ptr as *mut u8,
                len,
            })
        }
    }

    pub fn as_slice(&self) -> &[u8] {
        unsafe { std::slice::from_raw_parts(self.ptr, self.len) }
    }

    pub fn as_mut_slice(&mut self) -> &mut [u8] {
        unsafe { std::slice::from_raw_parts_mut(self.ptr, self.len) }
    }

    pub fn unmap(&self) {
        unsafe {
            libc::munmap(self.ptr as *mut libc::c_void, self.len);
        }
    }
}

#[link(name = "android")]
extern "C" {
    fn AHardwareBuffer_recvHandleFromUnixSocket(
        fd: libc::c_int,
        out: *mut *mut libc::c_void,
    ) -> libc::c_int;
    fn AHardwareBuffer_sendHandleToUnixSocket(
        handle: *const libc::c_void,
        fd: libc::c_int,
    ) -> libc::c_int;
    fn AHardwareBuffer_release(handle: *mut libc::c_void);
}

/// Owned AHardwareBuffer handle received from a DRI3 AHB socket.
pub struct AhbMem {
    handle: *mut libc::c_void,
    /// Fallback raw socket fd when the client did not use the AHB handshake.
    fd: i32,
}

unsafe impl Send for AhbMem {}

impl AhbMem {
    pub fn from_socket(fd: i32) -> Self {
        if fd < 0 {
            return Self {
                handle: std::ptr::null_mut(),
                fd: -1,
            };
        }
        let mut handle: *mut libc::c_void = std::ptr::null_mut();
        let one = 1u8;
        let sent = unsafe {
            libc::send(
                fd,
                &one as *const u8 as *const libc::c_void,
                1,
                libc::MSG_NOSIGNAL,
            )
        };
        let ok = sent == 1
            && unsafe { AHardwareBuffer_recvHandleFromUnixSocket(fd, &mut handle) } == 0
            && !handle.is_null();
        if ok {
            unsafe { libc::close(fd) };
            Self { handle, fd: -1 }
        } else {
            // Not the Winlator AHB-socket protocol; keep the raw fd.
            Self { handle: std::ptr::null_mut(), fd }
        }
    }

    pub fn is_handle(&self) -> bool {
        !self.handle.is_null()
    }

    /// Returns (fd passed to Java, peer kept open until the callback returns).
    pub fn make_socket(&self) -> Option<(i32, i32)> {
        if !self.handle.is_null() {
            let mut fds = [0i32; 2];
            if unsafe { libc::socketpair(libc::AF_UNIX, libc::SOCK_STREAM, 0, fds.as_mut_ptr()) } != 0 {
                return None;
            }
            if unsafe { AHardwareBuffer_sendHandleToUnixSocket(self.handle, fds[0]) } == 0 {
                Some((fds[1], fds[0]))
            } else {
                unsafe {
                    libc::close(fds[0]);
                    libc::close(fds[1]);
                }
                None
            }
        } else if self.fd >= 0 {
            let dup = unsafe { libc::dup(self.fd) };
            if dup >= 0 {
                Some((dup, -1))
            } else {
                None
            }
        } else {
            None
        }
    }

    pub fn release(&self) {
        if !self.handle.is_null() {
            unsafe { AHardwareBuffer_release(self.handle) };
        }
        if self.fd >= 0 {
            unsafe { libc::close(self.fd) };
        }
    }
}

pub enum Mem {
    Cpu(Vec<u8>),
    Mapped(MappedMem),
    /// Opaque AHardwareBuffer; pixels are never touched in Rust.
    Ahb(AhbMem),
}

pub struct Drawable {
    pub id: u32,
    pub width: i32,
    pub height: i32,
    pub depth: u8,
    pub visual: u32,
    pub mem: Mem,
    pub direct_scanout: bool,
    /// Some CPU drawing happened since the last state flush.
    pub cpu_drawn: bool,
}

impl Drawable {
    pub fn new_cpu(id: u32, width: i32, height: i32, depth: u8, visual: u32) -> Option<Self> {
        let len = buffer_len(width, height)?;
        Some(Self {
            id,
            width,
            height,
            depth,
            visual,
            mem: Mem::Cpu(vec![0u8; len]),
            direct_scanout: false,
            cpu_drawn: false,
        })
    }

    pub fn stride(&self) -> i32 {
        self.width.saturating_mul(4)
    }

    pub fn buffer(&self) -> Option<&[u8]> {
        match &self.mem {
            Mem::Cpu(v) => Some(v),
            Mem::Mapped(m) => Some(m.as_slice()),
            Mem::Ahb(_) => None,
        }
    }

    pub fn buffer_mut(&mut self) -> Option<&mut [u8]> {
        match &mut self.mem {
            Mem::Cpu(v) => Some(v),
            Mem::Mapped(m) => Some(m.as_mut_slice()),
            Mem::Ahb(_) => None,
        }
    }

    pub fn is_ahb(&self) -> bool {
        matches!(self.mem, Mem::Ahb(_))
    }

    #[allow(dead_code)]
    fn pixel(&self, x: i32, y: i32) -> Option<u32> {
        if x < 0 || y < 0 || x >= self.width || y >= self.height {
            return None;
        }
        let buf = self.buffer()?;
        let i = ((y as usize) * (self.width as usize) + x as usize).checked_mul(4)?;
        let b = *buf.get(i)? as u32;
        let g = *buf.get(i + 1)? as u32;
        let r = *buf.get(i + 2)? as u32;
        Some((r << 16) | (g << 8) | b)
    }

    fn put_pixel_word(&mut self, x: i32, y: i32, word: u32) {
        if x < 0 || y < 0 || x >= self.width || y >= self.height {
            return;
        }
        let w = self.width as usize;
        let i = (y as usize) * w + x as usize;
        if let Some(buf) = self.buffer_mut() {
            let i = i * 4;
            if i + 3 < buf.len() {
                buf[i] = (word & 0xff) as u8;
                buf[i + 1] = ((word >> 8) & 0xff) as u8;
                buf[i + 2] = ((word >> 16) & 0xff) as u8;
                buf[i + 3] = ((word >> 24) & 0xff) as u8;
            }
        }
    }

    pub fn mark_cpu_drawn(&mut self) {
        self.cpu_drawn = true;
    }

    /// Fills with a B,G,R,255 pattern; `color` is 0xRRGGBB.
    pub fn fill_rect(&mut self, x: i32, y: i32, w: i32, h: i32, color: u32, clip: Option<&[ClipRect]>) {
        let (x, y, w, h) = intersect_rect(x, y, w, h, self.width, self.height);
        if w <= 0 || h <= 0 {
            return;
        }
        let bytes = [
            (color & 0xff) as u8,
            ((color >> 8) & 0xff) as u8,
            ((color >> 16) & 0xff) as u8,
            0xff,
        ];
        let stride = self.width.max(1) as usize;
        let Some(buf) = self.buffer_mut() else { return };
        for_each_clip(clip, x, y, w, h, &mut |cx, cy, cw, ch| {
            for row in cy..cy + ch {
                let start = (row as usize * stride + cx as usize) * 4;
                let end = start + cw as usize * 4;
                if end > buf.len() {
                    continue;
                }
                for px in buf[start..end].chunks_exact_mut(4) {
                    px.copy_from_slice(&bytes);
                }
            }
        });
        self.mark_cpu_drawn();
    }

    pub fn fill_all(&mut self, color: u32) {
        let (w, h) = (self.width, self.height);
        self.fill_rect(0, 0, w, h, color, None);
    }

    /// Copies from another drawable. Same-drawable copies must be cloned by the caller.
    pub fn copy_area(
        &mut self,
        src: &Drawable,
        mut sx: i32,
        mut sy: i32,
        mut dx: i32,
        mut dy: i32,
        mut w: i32,
        mut h: i32,
        func: Function,
        clip: Option<&[ClipRect]>,
    ) {
        if w <= 0 || h <= 0 {
            return;
        }
        if sx < 0 {
            dx -= sx;
            w += sx;
            sx = 0;
        }
        if sy < 0 {
            dy -= sy;
            h += sy;
            sy = 0;
        }
        if dx < 0 {
            sx -= dx;
            w += dx;
            dx = 0;
        }
        if dy < 0 {
            sy -= dy;
            h += dy;
            dy = 0;
        }
        if sx >= src.width || sy >= src.height || dx >= self.width || dy >= self.height {
            return;
        }
        w = w.min(src.width - sx).min(self.width - dx);
        h = h.min(src.height - sy).min(self.height - dy);
        if w <= 0 || h <= 0 {
            return;
        }
        let Some(src_buf) = src.buffer() else { return };
        let src_stride = src.width.max(1) as usize;
        let dst_stride = self.width.max(1) as usize;
        let Some(dst_buf) = self.buffer_mut() else { return };

        if func == Function::Copy && clip.is_none() {
            for row in 0..h as usize {
                let s = ((sy as usize + row) * src_stride + sx as usize) * 4;
                let d = ((dy as usize + row) * dst_stride + dx as usize) * 4;
                let n = w as usize * 4;
                if s + n <= src_buf.len() && d + n <= dst_buf.len() {
                    dst_buf[d..d + n].copy_from_slice(&src_buf[s..s + n]);
                }
            }
            self.mark_cpu_drawn();
            return;
        }

        for_each_clip(clip, dx, dy, w, h, &mut |cx, cy, cw, ch| {
            for row in cy..cy + ch {
                let syy = (sy + (row - dy)) as usize;
                for col in cx..cx + cw {
                    let sxx = (sx + (col - dx)) as usize;
                    let s = (syy * src_stride + sxx) * 4;
                    let d = (row as usize * dst_stride + col as usize) * 4;
                    if s + 3 >= src_buf.len() || d + 3 >= dst_buf.len() {
                        continue;
                    }
                    let sc = ((src_buf[s] as u32) << 16)
                        | ((src_buf[s + 1] as u32) << 8)
                        | src_buf[s + 2] as u32;
                    let dc = ((dst_buf[d] as u32) << 16)
                        | ((dst_buf[d + 1] as u32) << 8)
                        | dst_buf[d + 2] as u32;
                    let out = apply_func(func, sc, dc);
                    dst_buf[d] = (out >> 16) as u8;
                    dst_buf[d + 1] = (out >> 8) as u8;
                    dst_buf[d + 2] = out as u8;
                }
            }
        });
        self.mark_cpu_drawn();
    }

    /// PutImage/MIT-SHM image copy. `src_stride_px` is the source row length in pixels.
    #[allow(clippy::too_many_arguments)]
    pub fn draw_image(
        &mut self,
        src: &[u8],
        src_stride_px: i32,
        sx: i32,
        sy: i32,
        dx: i32,
        dy: i32,
        w: i32,
        h: i32,
        depth: u8,
        clip: Option<&[ClipRect]>,
    ) {
        if w <= 0 || h <= 0 {
            return;
        }
        if depth == 1 {
            // Bitmap format, same byte padding and 0x00FFFFFF/0 words as the
            // Java native helper (alpha byte stays zero).
            let stride = (((w + 31) >> 5) << 2).max(1) as usize;
            let rows = h.min(self.height.max(0));
            let cols = w.min(self.width.max(0));
            for row in 0..rows {
                for col in 0..cols {
                    let bit = {
                        let off = row as usize * stride + (col as usize >> 3);
                        match src.get(off) {
                            Some(b) => (*b >> (col & 7)) & 1,
                            None => 0,
                        }
                    };
                    let word = if bit != 0 { 0x00ff_ffffu32 } else { 0 };
                    self.put_pixel_word(col, row, word);
                }
            }
            self.mark_cpu_drawn();
            return;
        }
        if depth != 24 && depth != 32 {
            return;
        }
        let stride = src_stride_px.max(1) as usize;
        let src_w = stride as i32;
        let src_h = (src.len() / (stride * 4)) as i32;
        let (mut sx, mut sy, mut dx, mut dy, mut w, mut h) = (sx, sy, dx, dy, w, h);
        if sx < 0 {
            dx -= sx;
            w += sx;
            sx = 0;
        }
        if sy < 0 {
            dy -= sy;
            h += sy;
            sy = 0;
        }
        if w <= 0 || h <= 0 || sx >= src_w || sy >= src_h {
            return;
        }
        let (x, y, cw, ch) = intersect_rect(dx, dy, w.min(src_w - sx), h.min(src_h - sy), self.width, self.height);
        if cw <= 0 || ch <= 0 {
            return;
        }
        let dst_stride = self.width.max(1) as usize;
        let Some(buf) = self.buffer_mut() else { return };
        for_each_clip(clip, x, y, cw, ch, &mut |cx, cy, cw2, ch2| {
            for row in cy..cy + ch2 {
                let srow = (sy + (row - dy)) as usize;
                let scol = (sx + (cx - dx)) as usize;
                let s = (srow * stride + scol) * 4;
                let d = (row as usize * dst_stride + cx as usize) * 4;
                let n = cw2 as usize * 4;
                if s + n <= src.len() && d + n <= buf.len() {
                    buf[d..d + n].copy_from_slice(&src[s..s + n]);
                }
            }
        });
        self.mark_cpu_drawn();
    }

    pub fn get_image(&self, x: i32, y: i32, w: i32, h: i32) -> Vec<u8> {
        let out_len = match buffer_len(w, h) {
            Some(n) => n,
            None => return Vec::new(),
        };
        let mut out = vec![0u8; out_len];
        if w <= 0 || h <= 0 {
            return out;
        }
        let cx = x.clamp(0, self.width.saturating_sub(1));
        let cy = y.clamp(0, self.height.saturating_sub(1));
        let cw = w.min(self.width - cx).max(0);
        let ch = h.min(self.height - cy).max(0);
        let Some(src) = self.buffer() else { return out };
        let src_stride = self.width.max(1) as usize;
        for row in 0..ch as usize {
            let s = ((cy as usize + row) * src_stride + cx as usize) * 4;
            let d = row * w.max(0) as usize * 4;
            let n = cw as usize * 4;
            if s + n <= src.len() && d + n <= out.len() {
                out[d..d + n].copy_from_slice(&src[s..s + n]);
            }
        }
        out
    }

    pub fn draw_lines(&mut self, points: &[(i32, i32)], color: u32, line_width: i32, clip: Option<&[ClipRect]>) {
        if line_width <= 0 {
            return;
        }
        for pair in points.windows(2) {
            self.draw_line(pair[0].0, pair[0].1, pair[1].0, pair[1].1, color, line_width, clip);
        }
    }

    #[allow(clippy::too_many_arguments)]
    pub fn draw_line(
        &mut self,
        x0: i32,
        y0: i32,
        x1: i32,
        y1: i32,
        color: u32,
        line_width: i32,
        clip: Option<&[ClipRect]>,
    ) {
        if line_width <= 0 {
            return;
        }
        let max_x = (self.width - line_width).max(0);
        let max_y = (self.height - line_width).max(0);
        let mut x0 = x0.clamp(0, max_x);
        let mut y0 = y0.clamp(0, max_y);
        let x1 = x1.clamp(0, max_x);
        let y1 = y1.clamp(0, max_y);
        let dx = (x1 - x0).abs();
        let dy = -(y1 - y0).abs();
        let sx = if x0 < x1 { 1 } else { -1 };
        let sy = if y0 < y1 { 1 } else { -1 };
        let mut err = dx + dy;
        let mut guard = 0usize;
        let max_steps = (self.width as usize + self.height as usize + 2) * 2;
        loop {
            self.fill_rect(x0, y0, line_width, line_width, color, clip);
            if x0 == x1 && y0 == y1 {
                break;
            }
            guard += 1;
            if guard > max_steps {
                break;
            }
            let e2 = err * 2;
            if e2 >= dy {
                err += dy;
                x0 += sx;
            }
            if e2 <= dx {
                err += dx;
                y0 += sy;
            }
        }
    }
}

pub fn buffer_len(width: i32, height: i32) -> Option<usize> {
    if width <= 0 || height <= 0 || width > 32768 || height > 32768 {
        return None;
    }
    let px = (width as usize).checked_mul(height as usize)?;
    let len = px.checked_mul(4)?;
    if len > 512 * 1024 * 1024 {
        return None;
    }
    Some(len)
}

fn intersect_rect(x: i32, y: i32, w: i32, h: i32, maxw: i32, maxh: i32) -> (i32, i32, i32, i32) {
    if w <= 0 || h <= 0 || maxw <= 0 || maxh <= 0 {
        return (0, 0, 0, 0);
    }
    let x1 = x.max(0);
    let y1 = y.max(0);
    let x2 = x.saturating_add(w).min(maxw);
    let y2 = y.saturating_add(h).min(maxh);
    if x2 <= x1 || y2 <= y1 {
        return (0, 0, 0, 0);
    }
    (x1, y1, x2 - x1, y2 - y1)
}

fn for_each_clip(
    clip: Option<&[ClipRect]>,
    x: i32,
    y: i32,
    w: i32,
    h: i32,
    f: &mut dyn FnMut(i32, i32, i32, i32),
) {
    match clip {
        None => f(x, y, w, h),
        Some(rects) => {
            for r in rects {
                let x1 = x.max(r.x);
                let y1 = y.max(r.y);
                let x2 = x.saturating_add(w).min(r.x.saturating_add(r.w));
                let y2 = y.saturating_add(h).min(r.y.saturating_add(r.h));
                if x2 > x1 && y2 > y1 {
                    f(x1, y1, x2 - x1, y2 - y1);
                }
            }
        }
    }
}

fn apply_func(f: Function, src: u32, dst: u32) -> u32 {
    match f {
        Function::Clear => 0x000000,
        Function::And => src & dst,
        Function::AndReverse => src & !dst,
        Function::Copy => src,
        Function::AndInverted => !src & dst,
        Function::NoOp => dst,
        Function::Xor => src ^ dst,
        Function::Or => src | dst,
        Function::Nor => !(src | dst),
        Function::Equiv => !(src ^ dst),
        Function::Invert => !dst,
        Function::OrReverse => src | !dst,
        Function::CopyInverted => !src,
        Function::OrInverted => !src | dst,
        Function::Nand => !(src & dst),
        Function::Set => 0xffffff,
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn fill_and_copy_are_clipped() {
        let mut d = Drawable::new_cpu(1, 4, 3, 32, 1).unwrap();
        d.fill_rect(-2, -1, 4, 3, 0xff0000, None);
        assert_eq!(d.pixel(0, 0), Some(0xff0000));
        assert_eq!(d.pixel(3, 2), Some(0));
        let mut c = Drawable::new_cpu(2, 4, 3, 32, 1).unwrap();
        c.copy_area(&d, 0, 0, 1, 1, 4, 3, Function::Copy, None);
        assert_eq!(c.pixel(1, 1), Some(0xff0000));
        assert_eq!(c.pixel(0, 0), Some(0));
    }
}