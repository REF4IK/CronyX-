//! X11 wire primitives: endian-aware reader/writer and X errors.

#[derive(Debug, Clone, Copy)]
pub struct XError {
    pub code: u8,
    pub data: u32,
}

impl XError {
    pub const fn new(code: u8, data: u32) -> Self {
        Self { code, data }
    }
}

pub type XResult<T> = Result<T, XError>;

pub const BAD_VALUE: u8 = 2;
pub const BAD_WINDOW: u8 = 3;
pub const BAD_PIXMAP: u8 = 4;
pub const BAD_ATOM: u8 = 5;
pub const BAD_CURSOR: u8 = 6;
pub const BAD_MATCH: u8 = 8;
pub const BAD_DRAWABLE: u8 = 9;
pub const BAD_ACCESS: u8 = 10;
pub const BAD_ALLOC: u8 = 11;
pub const BAD_GC: u8 = 13;
pub const BAD_ID_CHOICE: u8 = 14;
pub const BAD_LENGTH: u8 = 16;
pub const BAD_IMPLEMENTATION: u8 = 17;
pub const BAD_SHM_SEGMENT: u8 = 128;
pub const BAD_FENCE: u8 = 130;

pub fn bad_value(v: i32) -> XError {
    XError::new(BAD_VALUE, v as u32)
}
pub fn bad_window(v: u32) -> XError {
    XError::new(BAD_WINDOW, v)
}
pub fn bad_pixmap(v: u32) -> XError {
    XError::new(BAD_PIXMAP, v)
}
pub fn bad_atom(v: i32) -> XError {
    XError::new(BAD_ATOM, v as u32)
}
pub fn bad_drawable(v: u32) -> XError {
    XError::new(BAD_DRAWABLE, v)
}
pub fn bad_gc(v: u32) -> XError {
    XError::new(BAD_GC, v)
}
pub fn bad_cursor(v: u32) -> XError {
    XError::new(BAD_CURSOR, v)
}
pub fn bad_id(v: u32) -> XError {
    XError::new(BAD_ID_CHOICE, v)
}
pub fn bad_match() -> XError {
    XError::new(BAD_MATCH, 0)
}
pub fn bad_access() -> XError {
    XError::new(BAD_ACCESS, 0)
}
pub fn bad_alloc() -> XError {
    XError::new(BAD_ALLOC, 0)
}
pub fn bad_length() -> XError {
    XError::new(BAD_LENGTH, 0)
}
pub fn bad_implementation() -> XError {
    XError::new(BAD_IMPLEMENTATION, 0)
}

#[derive(Clone)]
pub struct Reader<'a> {
    data: &'a [u8],
    pos: usize,
    be: bool,
}

impl<'a> Reader<'a> {
    pub fn new(data: &'a [u8], be: bool) -> Self {
        Self { data, pos: 0, be }
    }

    pub fn pos(&self) -> usize {
        self.pos
    }

    pub fn remaining(&self) -> usize {
        self.data.len().saturating_sub(self.pos)
    }

    pub fn is_empty(&self) -> bool {
        self.remaining() == 0
    }

    pub fn u8(&mut self) -> XResult<u8> {
        let v = *self.data.get(self.pos).ok_or_else(bad_length)?;
        self.pos += 1;
        Ok(v)
    }

    pub fn i8(&mut self) -> XResult<i8> {
        Ok(self.u8()? as i8)
    }

    pub fn u16(&mut self) -> XResult<u16> {
        let b = self.data.get(self.pos..self.pos + 2).ok_or_else(bad_length)?;
        self.pos += 2;
        Ok(if self.be {
            u16::from_be_bytes([b[0], b[1]])
        } else {
            u16::from_le_bytes([b[0], b[1]])
        })
    }

    pub fn i16(&mut self) -> XResult<i16> {
        Ok(self.u16()? as i16)
    }

    pub fn u32(&mut self) -> XResult<u32> {
        let b = self.data.get(self.pos..self.pos + 4).ok_or_else(bad_length)?;
        self.pos += 4;
        Ok(if self.be {
            u32::from_be_bytes([b[0], b[1], b[2], b[3]])
        } else {
            u32::from_le_bytes([b[0], b[1], b[2], b[3]])
        })
    }

    pub fn i32(&mut self) -> XResult<i32> {
        Ok(self.u32()? as i32)
    }

    pub fn u64(&mut self) -> XResult<u64> {
        let b = self.data.get(self.pos..self.pos + 8).ok_or_else(bad_length)?;
        self.pos += 8;
        let mut a = [0u8; 8];
        a.copy_from_slice(b);
        Ok(if self.be {
            u64::from_be_bytes(a)
        } else {
            u64::from_le_bytes(a)
        })
    }

    pub fn i64(&mut self) -> XResult<i64> {
        Ok(self.u64()? as i64)
    }

    pub fn bytes(&mut self, n: usize) -> XResult<&'a [u8]> {
        let end = self.pos.checked_add(n).ok_or_else(bad_length)?;
        let b = self.data.get(self.pos..end).ok_or_else(bad_length)?;
        self.pos = end;
        Ok(b)
    }

    pub fn skip(&mut self, n: usize) -> XResult<()> {
        let end = self.pos.checked_add(n).ok_or_else(bad_length)?;
        if end > self.data.len() {
            return Err(bad_length());
        }
        self.pos = end;
        Ok(())
    }

    pub fn skip_pad(&mut self, n: usize) -> XResult<()> {
        self.skip(n)
    }

    /// Reads `n` bytes and skips padding to a 4-byte boundary.
    pub fn string8(&mut self) -> XResult<(Vec<u8>, usize)> {
        let n = match self.u8() {
            Ok(v) => v as usize,
            Err(_) => return Err(bad_length()),
        };
        let b = self.bytes(n)?.to_vec();
        let pad = (4 - (n & 3)) & 3;
        self.skip(pad)?;
        Ok((b, n))
    }
}

pub struct Writer {
    pub buf: Vec<u8>,
    be: bool,
}

impl Writer {
    pub fn new(be: bool) -> Self {
        Self {
            buf: Vec::with_capacity(64),
            be,
        }
    }

    pub fn with_capacity(be: bool, n: usize) -> Self {
        Self {
            buf: Vec::with_capacity(n),
            be,
        }
    }

    pub fn len(&self) -> usize {
        self.buf.len()
    }

    pub fn u8(&mut self, v: u8) {
        self.buf.push(v);
    }

    pub fn i8(&mut self, v: i8) {
        self.buf.push(v as u8);
    }

    pub fn u16(&mut self, v: u16) {
        if self.be {
            self.buf.extend_from_slice(&v.to_be_bytes());
        } else {
            self.buf.extend_from_slice(&v.to_le_bytes());
        }
    }

    pub fn i16(&mut self, v: i16) {
        self.u16(v as u16);
    }

    pub fn u32(&mut self, v: u32) {
        if self.be {
            self.buf.extend_from_slice(&v.to_be_bytes());
        } else {
            self.buf.extend_from_slice(&v.to_le_bytes());
        }
    }

    pub fn i32(&mut self, v: i32) {
        self.u32(v as u32);
    }

    pub fn u64(&mut self, v: u64) {
        if self.be {
            self.buf.extend_from_slice(&v.to_be_bytes());
        } else {
            self.buf.extend_from_slice(&v.to_le_bytes());
        }
    }

    pub fn i64(&mut self, v: i64) {
        self.u64(v as u64);
    }

    pub fn bytes(&mut self, b: &[u8]) {
        self.buf.extend_from_slice(b);
    }

    pub fn pad(&mut self, n: usize) {
        self.buf.resize(self.buf.len() + n, 0);
    }

    pub fn string8(&mut self, s: &[u8]) {
        self.bytes(s);
        let pad = (4 - (s.len() & 3)) & 3;
        self.pad(pad);
    }

    pub fn into_vec(mut self) -> Vec<u8> {
        // Replies are always a multiple of four bytes; a trailing pad keeps
        // clients from desynchronising on malformed short replies.
        let rem = self.buf.len() & 3;
        if rem != 0 {
            self.buf.resize(self.buf.len() + (4 - rem), 0);
        }
        self.buf
    }
}

pub fn error_reply(be: bool, seq: u16, code: u8, data: u32, minor: u8, major: u8) -> Vec<u8> {
    let mut w = Writer::new(be);
    w.u8(0);
    w.u8(code);
    w.u16(seq);
    w.u32(data);
    w.u16((minor as i8 as i16) as u16);
    w.u8(major);
    w.pad(21);
    w.into_vec()
}

/// Mirrors Java `readString8` but does not trust the length field.
pub fn latin1_string(bytes: &[u8]) -> String {
    bytes.iter().map(|&b| b as char).collect()
}

pub fn be_from_byte(b: u8) -> bool {
    b == b'B'
}