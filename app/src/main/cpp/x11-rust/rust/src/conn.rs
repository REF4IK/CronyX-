//! AF_UNIX listener, epoll loop, per-client buffers and SCM_RIGHTS handling.

use std::collections::{HashMap, VecDeque};
use std::sync::{Arc, Mutex};

use crate::proto::{bad_length, be_from_byte, Writer};
use crate::server::Inner;

pub struct ConnIo {
    pub fd: i32,
    pub input: Vec<u8>,
    pub ancillary: VecDeque<i32>,
    pub be: bool,
    pub auth: bool,
    pub seq: u16,
    pub request_data: u8,
    pub dead: bool,
}

impl ConnIo {
    fn new(fd: i32, be: bool) -> Self {
        Self {
            fd,
            input: Vec::with_capacity(262144),
            ancillary: VecDeque::new(),
            be,
            auth: false,
            seq: 0,
            request_data: 0,
            dead: false,
        }
    }
}

pub struct ClientInfo {
    pub uid: u32,
    pub base: u32,
    pub io: Mutex<ConnIo>,
    write_lock: Mutex<()>,
}

impl ClientInfo {
    pub fn new(uid: u32, base: u32, fd: i32) -> Self {
        Self {
            uid,
            base,
            io: Mutex::new(ConnIo::new(fd, false)),
            write_lock: Mutex::new(()),
        }
    }

    pub fn send(&self, bytes: &[u8]) -> bool {
        let _guard = match self.write_lock.lock() {
            Ok(g) => g,
            Err(e) => e.into_inner(),
        };
        let fd = match self.io.lock() {
            Ok(io) => {
                if io.dead {
                    return false;
                }
                io.fd
            }
            Err(_) => return false,
        };
        if write_all(fd, bytes) {
            true
        } else {
            if let Ok(mut io) = self.io.lock() {
                io.dead = true;
            }
            false
        }
    }

    pub fn seq_be(&self) -> (u16, bool) {
        match self.io.lock() {
            Ok(io) => (io.seq, io.be),
            Err(_) => (0, false),
        }
    }

    pub fn take_ancillary(&self) -> i32 {
        match self.io.lock() {
            Ok(mut io) => io.ancillary.pop_front().unwrap_or(-1),
            Err(_) => -1,
        }
    }

    pub fn is_dead(&self) -> bool {
        self.io.lock().map(|io| io.dead).unwrap_or(true)
    }

    /// Stops new writes before the socket fd is closed by the epoll thread.
    pub fn shutdown(&self) {
        let _guard = match self.write_lock.lock() {
            Ok(g) => g,
            Err(e) => e.into_inner(),
        };
        if let Ok(mut io) = self.io.lock() {
            io.dead = true;
        }
    }
}

pub fn write_all(fd: i32, bytes: &[u8]) -> bool {
    let mut off = 0usize;
    while off < bytes.len() {
        let n = unsafe {
            libc::send(
                fd,
                bytes[off..].as_ptr() as *const libc::c_void,
                bytes.len() - off,
                libc::MSG_NOSIGNAL,
            )
        };
        if n > 0 {
            off += n as usize;
        } else if n == 0 {
            return false;
        } else {
            let err = std::io::Error::last_os_error().raw_os_error().unwrap_or(0);
            if err == libc::EINTR {
                continue;
            }
            return false;
        }
    }
    true
}

pub enum Recv {
    Data(usize),
    WouldBlock,
    Closed,
}

pub fn recv_client(fd: i32, out: &mut Vec<u8>, ancillary: &mut VecDeque<i32>) -> Recv {
    let mut stack = [0u8; 65536];
    let mut ctrl = [0u64; 32];
    let mut iov = libc::iovec {
        iov_base: stack.as_mut_ptr() as *mut libc::c_void,
        iov_len: stack.len(),
    };
    let mut msg: libc::msghdr = unsafe { std::mem::zeroed() };
    msg.msg_iov = &mut iov;
    msg.msg_iovlen = 1;
    msg.msg_control = ctrl.as_mut_ptr() as *mut libc::c_void;
    msg.msg_controllen = std::mem::size_of_val(&ctrl) as _;
    let n = unsafe { libc::recvmsg(fd, &mut msg, libc::MSG_DONTWAIT) };
    if n > 0 {
        out.extend_from_slice(&stack[..n as usize]);
        unsafe {
            let mut cmsg = libc::CMSG_FIRSTHDR(&msg);
            while !cmsg.is_null() {
                if (*cmsg).cmsg_level == libc::SOL_SOCKET && (*cmsg).cmsg_type == libc::SCM_RIGHTS {
                    let hdr_len = libc::CMSG_LEN(0) as usize;
                    let total = (*cmsg).cmsg_len as usize;
                    if total >= hdr_len {
                        let count = (total - hdr_len) / std::mem::size_of::<i32>();
                        let data = libc::CMSG_DATA(cmsg) as *const i32;
                        for i in 0..count {
                            let got = *data.add(i);
                            if got >= 0 {
                                ancillary.push_back(got);
                            }
                        }
                    }
                }
                cmsg = libc::CMSG_NXTHDR(&msg, cmsg);
            }
        }
        Recv::Data(n as usize)
    } else if n == 0 {
        Recv::Closed
    } else {
        let err = std::io::Error::last_os_error().raw_os_error().unwrap_or(0);
        if err == libc::EAGAIN || err == libc::EWOULDBLOCK || err == libc::EINTR {
            Recv::WouldBlock
        } else {
            Recv::Closed
        }
    }
}

pub fn create_listener(path: &str) -> Option<i32> {
    if path.as_bytes().len() >= 108 {
        return None;
    }
    if let Some(parent) = std::path::Path::new(path).parent() {
        let _ = std::fs::create_dir_all(parent);
    }
    let fd = unsafe { libc::socket(libc::AF_UNIX, libc::SOCK_STREAM, 0) };
    if fd < 0 {
        return None;
    }
    let cpath = match std::ffi::CString::new(path) {
        Ok(c) => c,
        Err(_) => {
            unsafe { libc::close(fd) };
            return None;
        }
    };
    unsafe {
        libc::unlink(cpath.as_ptr());
        let mut addr: libc::sockaddr_un = std::mem::zeroed();
        addr.sun_family = libc::AF_UNIX as libc::sa_family_t;
        let bytes = path.as_bytes();
        for (i, b) in bytes.iter().enumerate() {
            addr.sun_path[i] = *b as libc::c_char;
        }
        let len = (std::mem::size_of::<libc::sa_family_t>() + bytes.len()) as libc::socklen_t;
        if libc::bind(fd, &addr as *const _ as *const libc::sockaddr, len) < 0 {
            libc::close(fd);
            return None;
        }
        if libc::listen(fd, 10) < 0 {
            libc::close(fd);
            return None;
        }
    }
    Some(fd)
}

pub fn epoll_add(epoll_fd: i32, fd: i32, events: u32) -> bool {
    let mut ev = libc::epoll_event {
        events,
        u64: fd as u64,
    };
    unsafe { libc::epoll_ctl(epoll_fd, libc::EPOLL_CTL_ADD, fd, &mut ev) == 0 }
}

pub fn epoll_del(epoll_fd: i32, fd: i32) {
    unsafe {
        libc::epoll_ctl(epoll_fd, libc::EPOLL_CTL_DEL, fd, std::ptr::null_mut());
    }
}

enum Extract {
    NeedMore,
    Handshake { be: bool, major: u16 },
    Request {
        opcode: u8,
        data: u8,
        seq: u16,
        payload: Vec<u8>,
    },
    Bad,
}

fn extract(client: &ClientInfo) -> Extract {
    let mut io = match client.io.lock() {
        Ok(v) => v,
        Err(_) => return Extract::Bad,
    };
    if !io.auth {
        if io.input.len() < 12 {
            return Extract::NeedMore;
        }
        let be = be_from_byte(io.input[0]);
        let rd = |off: usize| -> u16 {
            let a = io.input[off];
            let b = io.input[off + 1];
            if be {
                u16::from_be_bytes([a, b])
            } else {
                u16::from_le_bytes([a, b])
            }
        };
        let major = rd(2);
        let name_len = rd(6) as usize;
        let data_len = rd(8) as usize;
        let total = 12 + ((name_len + 3) & !3) + ((data_len + 3) & !3);
        if total < 12 || total > 1024 * 1024 {
            return Extract::Bad;
        }
        if io.input.len() < total {
            return Extract::NeedMore;
        }
        io.input.drain(..total);
        io.be = be;
        return Extract::Handshake { be, major };
    }

    if io.input.len() < 4 {
        return Extract::NeedMore;
    }
    let be = io.be;
    let n = |a: u8, b: u8| if be { u16::from_be_bytes([a, b]) } else { u16::from_le_bytes([a, b]) };
    let len16 = n(io.input[2], io.input[3]);
    let header = if len16 != 0 { 4 } else { 8 };
    if io.input.len() < header {
        return Extract::NeedMore;
    }
    let total = if len16 != 0 {
        (len16 as usize) * 4
    } else {
        let v = if be {
            u32::from_be_bytes([io.input[4], io.input[5], io.input[6], io.input[7]])
        } else {
            u32::from_le_bytes([io.input[4], io.input[5], io.input[6], io.input[7]])
        };
        match (v as usize).checked_mul(4) {
            Some(t) => t,
            None => return Extract::Bad,
        }
    };
    if total < header {
        return Extract::Bad;
    }
    // Java's BigReq max is 4194303 words (~16 MiB). Leave a little slack for
    // oversized PutImage payloads.
    if total > 20 * 1024 * 1024 {
        return Extract::Bad;
    }
    if io.input.len() < total {
        return Extract::NeedMore;
    }
    let opcode = io.input[0];
    let data = io.input[1];
    let payload = io.input[header..total].to_vec();
    io.input.drain(..total);
    io.seq = io.seq.wrapping_add(1);
    io.request_data = data;
    let seq = io.seq;
    Extract::Request {
        opcode,
        data,
        seq,
        payload,
    }
}

pub fn process_client(inner: &Arc<Inner>, client: &Arc<ClientInfo>) {
    loop {
        match extract(client) {
            Extract::NeedMore => break,
            Extract::Bad => {
                crate::log::error("bad request frame, closing connection");
                if let Ok(mut io) = client.io.lock() {
                    io.dead = true;
                }
                break;
            }
            Extract::Handshake { be, major } => {
                crate::log::info(&format!("handshake major={major} be={be}"));
                if major != 11 {
                    if let Ok(mut io) = client.io.lock() {
                        io.dead = true;
                    }
                    break;
                }
                let reply = inner.setup_reply(client.base, be);
                if !client.send(&reply) {
                    crate::log::error("setup reply send failed");
                    break;
                }
                if let Ok(mut io) = client.io.lock() {
                    io.auth = true;
                }
            }
            Extract::Request {
                opcode,
                data,
                seq,
                payload,
            } => {
                if !inner.handle_request(client, opcode, data, seq, &payload) {
                    break;
                }
                if client.is_dead() {
                    break;
                }
            }
        }
    }
}

pub fn run_epoll(inner: Arc<Inner>, listener_fd: i32, epoll_fd: i32, stop_fd: i32) {
    let mut clients: HashMap<i32, Arc<ClientInfo>> = HashMap::new();
    let mut events = [libc::epoll_event { events: 0, u64: 0 }; 16];
    loop {
        let n = unsafe { libc::epoll_wait(epoll_fd, events.as_mut_ptr(), events.len() as i32, -1) };
        if n < 0 {
            let err = std::io::Error::last_os_error().raw_os_error().unwrap_or(0);
            if err == libc::EINTR {
                continue;
            }
            break;
        }
        let mut stop = false;
        for ev in events.iter().take(n as usize) {
            let fd = ev.u64 as i32;
            if fd == stop_fd {
                stop = true;
                continue;
            }
            if fd == listener_fd {
                let cfd = unsafe { libc::accept(listener_fd, std::ptr::null_mut(), std::ptr::null_mut()) };
                if cfd >= 0 {
                    crate::log::info(&format!("client fd={cfd}"));
                    if let Some(client) = inner.accept_client(cfd) {
                        if epoll_add(epoll_fd, cfd, libc::EPOLLIN as u32) {
                            clients.insert(cfd, client);
                        } else {
                            unsafe { libc::close(cfd) };
                            inner.disconnect(client.uid);
                        }
                    } else {
                        unsafe { libc::close(cfd) };
                    }
                }
                continue;
            }
            let Some(client) = clients.get(&fd).cloned() else { continue };
            let (mut out, mut anc) = (Vec::new(), VecDeque::new());
            let mut closed = false;
            loop {
                match recv_client(fd, &mut out, &mut anc) {
                    Recv::Data(_) => continue,
                    Recv::WouldBlock => break,
                    Recv::Closed => {
                        closed = true;
                        break;
                    }
                }
            }
            if closed {
                crate::log::info(&format!("client fd={fd} closed"));
            }
            if !anc.is_empty() {
                if let Ok(mut io) = client.io.lock() {
                    io.ancillary.extend(anc);
                }
            }
            if !out.is_empty() {
                if let Ok(mut io) = client.io.lock() {
                    if io.input.len() + out.len() > 32 * 1024 * 1024 {
                        io.dead = true;
                    } else {
                        io.input.extend_from_slice(&out);
                    }
                }
                process_client(&inner, &client);
            }
            if closed || client.is_dead() {
                client.shutdown();
                epoll_del(epoll_fd, fd);
                unsafe { libc::close(fd) };
                clients.remove(&fd);
                inner.disconnect(client.uid);
            }
        }
        if stop {
            break;
        }
    }
    for (fd, client) in clients {
        client.shutdown();
        epoll_del(epoll_fd, fd);
        unsafe { libc::close(fd) };
        inner.disconnect(client.uid);
    }
    inner
        .stop_fd
        .store(-1, std::sync::atomic::Ordering::SeqCst);
    unsafe {
        libc::close(listener_fd);
        libc::close(stop_fd);
        libc::close(epoll_fd);
    }
}

pub fn setup_reply_bytes(
    be: bool,
    base: u32,
    id_mask: u32,
    root_id: u32,
    root_visual: u32,
    screen_w: i32,
    screen_h: i32,
    screen_depth: u8,
    root_event_mask: u32,
) -> Vec<u8> {
    const VENDOR: &[u8] = b"Elbrus Technologies, LLC";
    let mut w = Writer::with_capacity(be, 512);
    let vendor_words = (VENDOR.len() + 3) / 4;
    let depth_blocks = 2usize; // primary depth + 1-bit depth
    let displayable_visuals = 1usize;
    // The setup length counts everything after the 8-byte prefix, including the
    // remaining 32 bytes of the fixed setup.
    let additional = 8 + vendor_words + 6 + 10 + 2 * depth_blocks + 6 * displayable_visuals;
    w.u8(1);
    w.u8(0);
    w.u16(11);
    w.u16(0);
    w.u16(additional as u16);
    w.u32(1); // release number
    w.u32(base);
    w.u32(id_mask);
    w.u32(256); // motion buffer size
    w.u16(VENDOR.len() as u16);
    w.u16(65535);
    w.u8(1); // screens
    w.u8(3); // pixmap formats
    w.u8(0); // LSBFirst
    w.u8(0); // bitmap bit order
    w.u8(32);
    w.u8(32);
    w.u8(crate::input::MIN_KEYCODE);
    w.u8(crate::input::MAX_KEYCODE);
    w.u32(0);
    w.string8(VENDOR);
    for f in [(1u8, 1u8, 32u8), (24, 32, 32), (32, 32, 32)] {
        w.u8(f.0);
        w.u8(f.1);
        w.u8(f.2);
        w.pad(5);
    }
    // screen
    w.u32(root_id);
    w.u32(0); // default colormap
    w.u32(0x00ff_ffff);
    w.u32(0);
    w.u32(root_event_mask);
    w.u16(screen_w as u16);
    w.u16(screen_h as u16);
    w.u16((screen_w / 10) as u16);
    w.u16((screen_h / 10) as u16);
    w.u16(1);
    w.u16(1);
    w.u32(root_visual);
    w.u8(0); // backing stores
    w.u8(0); // save unders
    w.u8(screen_depth);
    w.u8(2); // allowed depths
    // depth block: primary TrueColor
    w.u8(screen_depth);
    w.u8(0);
    w.u16(1);
    w.u32(0);
    w.u32(1);
    w.u8(4);
    w.u8(24);
    w.u16(256);
    w.u32(0x00ff_0000);
    w.u32(0x0000_ff00);
    w.u32(0x0000_00ff);
    w.u32(0);
    // depth block: 1-bit, no displayable visual
    w.u8(1);
    w.u8(0);
    w.u16(0);
    w.u32(0);
    w.into_vec()
}

pub fn bad_request_reply(be: bool, seq: u16, opcode: u8, data: u8) -> Vec<u8> {
    crate::proto::error_reply(be, seq, bad_length().code, 0, data, opcode)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn setup_reply_length_is_consistent() {
        let b = setup_reply_bytes(false, 0x40_0000, 0x3f_ffff, 3, 1, 1280, 720, 32, 0);
        assert_eq!(b.len() % 4, 0);
        let additional = u16::from_le_bytes([b[6], b[7]]) as usize;
        assert_eq!(b.len(), 8 + additional * 4);
        assert_eq!(additional, 40);
    }
}