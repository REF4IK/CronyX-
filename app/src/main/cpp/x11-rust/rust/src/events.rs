//! X11 event encoders. Layouts follow `xserver/events/*.java`.

use crate::proto::Writer;

pub const KEY_PRESS: u32 = 1 << 0;
pub const KEY_RELEASE: u32 = 1 << 1;
pub const BUTTON_PRESS: u32 = 1 << 2;
pub const BUTTON_RELEASE: u32 = 1 << 3;
pub const ENTER_WINDOW: u32 = 1 << 4;
pub const LEAVE_WINDOW: u32 = 1 << 5;
pub const POINTER_MOTION: u32 = 1 << 6;
pub const BUTTON1_MOTION: u32 = 1 << 8;
pub const BUTTON2_MOTION: u32 = 1 << 9;
pub const BUTTON3_MOTION: u32 = 1 << 10;
pub const BUTTON4_MOTION: u32 = 1 << 11;
pub const BUTTON5_MOTION: u32 = 1 << 12;
pub const BUTTON_MOTION: u32 = 1 << 13;
pub const EXPOSURE: u32 = 1 << 15;
pub const STRUCTURE_NOTIFY: u32 = 1 << 17;
pub const RESIZE_REDIRECT: u32 = 1 << 18;
pub const SUBSTRUCTURE_NOTIFY: u32 = 1 << 19;
pub const SUBSTRUCTURE_REDIRECT: u32 = 1 << 20;
pub const FOCUS_CHANGE: u32 = 1 << 21;
pub const PROPERTY_CHANGE: u32 = 1 << 22;
pub const OWNER_GRAB_BUTTON: u32 = 1 << 24;

pub const PRESENT_COMPLETE_TYPE: u16 = 1;
pub const PRESENT_IDLE_TYPE: u16 = 2;
pub const PRESENT_COMPLETE_MASK: u32 = 1 << PRESENT_COMPLETE_TYPE;
pub const PRESENT_IDLE_MASK: u32 = 1 << PRESENT_IDLE_TYPE;

#[allow(clippy::too_many_arguments)]
pub fn input_event(
    be: bool,
    seq: u16,
    code: u8,
    detail: u8,
    timestamp: u32,
    root: u32,
    event: u32,
    child: u32,
    root_x: i32,
    root_y: i32,
    event_x: i32,
    event_y: i32,
    state: u32,
) -> Vec<u8> {
    let mut w = Writer::with_capacity(be, 32);
    w.u8(code);
    w.u8(detail);
    w.u16(seq);
    w.u32(timestamp);
    w.u32(root);
    w.u32(event);
    w.u32(child);
    w.i16(root_x as i16);
    w.i16(root_y as i16);
    w.i16(event_x as i16);
    w.i16(event_y as i16);
    w.u16(state as u16);
    w.u8(1);
    w.u8(0);
    w.into_vec()
}

#[allow(clippy::too_many_arguments)]
pub fn pointer_window_event(
    be: bool,
    seq: u16,
    code: u8,
    detail: u8,
    timestamp: u32,
    root: u32,
    event: u32,
    child: u32,
    root_x: i32,
    root_y: i32,
    event_x: i32,
    event_y: i32,
    state: u32,
    mode: u8,
    same_screen_focus: bool,
) -> Vec<u8> {
    let mut w = Writer::with_capacity(be, 32);
    w.u8(code);
    w.u8(detail);
    w.u16(seq);
    w.u32(timestamp);
    w.u32(root);
    w.u32(event);
    w.u32(child);
    w.i16(root_x as i16);
    w.i16(root_y as i16);
    w.i16(event_x as i16);
    w.i16(event_y as i16);
    w.u16(state as u16);
    w.u8(mode);
    w.u8(if same_screen_focus { 1 } else { 0 });
    w.into_vec()
}

pub fn expose(be: bool, seq: u16, window: u32, x: i32, y: i32, wd: i32, ht: i32) -> Vec<u8> {
    let mut w = Writer::with_capacity(be, 32);
    w.u8(12);
    w.u8(0);
    w.u16(seq);
    w.u32(window);
    w.i16(x as i16);
    w.i16(y as i16);
    w.i16(wd as i16);
    w.i16(ht as i16);
    w.u16(0);
    w.pad(14);
    w.into_vec()
}

#[allow(clippy::too_many_arguments)]
pub fn configure_notify(
    be: bool,
    seq: u16,
    event: u32,
    window: u32,
    above_sibling: u32,
    x: i32,
    y: i32,
    wd: i32,
    ht: i32,
    border: i32,
    override_redirect: bool,
) -> Vec<u8> {
    let mut w = Writer::with_capacity(be, 32);
    w.u8(22);
    w.u8(0);
    w.u16(seq);
    w.u32(event);
    w.u32(window);
    w.u32(above_sibling);
    w.i16(x as i16);
    w.i16(y as i16);
    w.i16(wd as i16);
    w.i16(ht as i16);
    w.i16(border as i16);
    w.u8(if override_redirect { 1 } else { 0 });
    w.pad(5);
    w.into_vec()
}

#[allow(clippy::too_many_arguments)]
pub fn configure_request(
    be: bool,
    seq: u16,
    parent: u32,
    window: u32,
    sibling: u32,
    x: i32,
    y: i32,
    wd: i32,
    ht: i32,
    border: i32,
    stack_mode: u32,
    value_mask: u32,
) -> Vec<u8> {
    let mut w = Writer::with_capacity(be, 32);
    w.u8(23);
    w.u8(stack_mode as u8);
    w.u16(seq);
    w.u32(parent);
    w.u32(window);
    w.u32(sibling);
    w.i16(x as i16);
    w.i16(y as i16);
    w.i16(wd as i16);
    w.i16(ht as i16);
    w.i16(border as i16);
    w.u16(value_mask as u16);
    w.pad(4);
    w.into_vec()
}

pub fn create_notify(be: bool, seq: u16, parent: u32, window: u32, x: i32, y: i32, wd: i32, ht: i32, border: i32, override_redirect: bool) -> Vec<u8> {
    let mut w = Writer::with_capacity(be, 32);
    w.u8(16);
    w.u8(0);
    w.u16(seq);
    w.u32(parent);
    w.u32(window);
    w.i16(x as i16);
    w.i16(y as i16);
    w.i16(wd as i16);
    w.i16(ht as i16);
    w.i16(border as i16);
    w.u8(if override_redirect { 1 } else { 0 });
    w.pad(9);
    w.into_vec()
}

pub fn destroy_notify(be: bool, seq: u16, event: u32, window: u32) -> Vec<u8> {
    let mut w = Writer::with_capacity(be, 32);
    w.u8(17);
    w.u8(0);
    w.u16(seq);
    w.u32(event);
    w.u32(window);
    w.pad(20);
    w.into_vec()
}

pub fn map_notify(be: bool, seq: u16, event: u32, window: u32, override_redirect: bool) -> Vec<u8> {
    let mut w = Writer::with_capacity(be, 32);
    w.u8(19);
    w.u8(0);
    w.u16(seq);
    w.u32(event);
    w.u32(window);
    w.u8(if override_redirect { 1 } else { 0 });
    w.pad(19);
    w.into_vec()
}

pub fn unmap_notify(be: bool, seq: u16, event: u32, window: u32) -> Vec<u8> {
    let mut w = Writer::with_capacity(be, 32);
    w.u8(18);
    w.u8(0);
    w.u16(seq);
    w.u32(event);
    w.u32(window);
    w.u8(0);
    w.pad(19);
    w.into_vec()
}

pub fn map_request(be: bool, seq: u16, parent: u32, window: u32) -> Vec<u8> {
    let mut w = Writer::with_capacity(be, 32);
    w.u8(20);
    w.u8(0);
    w.u16(seq);
    w.u32(parent);
    w.u32(window);
    w.pad(20);
    w.into_vec()
}

pub fn resize_request(be: bool, seq: u16, window: u32, wd: i32, ht: i32) -> Vec<u8> {
    let mut w = Writer::with_capacity(be, 32);
    w.u8(25);
    w.u8(0);
    w.u16(seq);
    w.u32(window);
    w.i16(wd as i16);
    w.i16(ht as i16);
    w.pad(20);
    w.into_vec()
}

pub fn property_notify(be: bool, seq: u16, window: u32, atom: u32, timestamp: u32, deleted: bool) -> Vec<u8> {
    let mut w = Writer::with_capacity(be, 32);
    w.u8(28);
    w.u8(0);
    w.u16(seq);
    w.u32(window);
    w.u32(atom);
    w.u32(timestamp);
    w.u8(if deleted { 1 } else { 0 });
    w.pad(15);
    w.into_vec()
}

pub fn mapping_notify(be: bool, seq: u16, request: u8, first: u8, count: u8) -> Vec<u8> {
    let mut w = Writer::with_capacity(be, 32);
    w.u8(34);
    w.u8(0);
    w.u16(seq);
    w.u8(request);
    w.u8(first);
    w.u8(count);
    w.pad(25);
    w.into_vec()
}

pub fn selection_clear(be: bool, seq: u16, timestamp: u32, owner: u32, selection: u32) -> Vec<u8> {
    let mut w = Writer::with_capacity(be, 32);
    w.u8(29);
    w.u8(0);
    w.u16(seq);
    w.u32(timestamp);
    w.u32(owner);
    w.u32(selection);
    w.pad(16);
    w.into_vec()
}

pub fn focus_event(be: bool, seq: u16, code: u8, detail: u8, event: u32, mode: u8) -> Vec<u8> {
    let mut w = Writer::with_capacity(be, 32);
    w.u8(code);
    w.u8(detail);
    w.u16(seq);
    w.u32(event);
    w.u8(mode);
    w.pad(23);
    w.into_vec()
}

pub fn reparent_notify(
    be: bool,
    seq: u16,
    event: u32,
    window: u32,
    parent: u32,
    x: i32,
    y: i32,
    override_redirect: bool,
) -> Vec<u8> {
    let mut w = Writer::with_capacity(be, 32);
    w.u8(21);
    w.u8(0);
    w.u16(seq);
    w.u32(event);
    w.u32(window);
    w.u32(parent);
    w.i16(x as i16);
    w.i16(y as i16);
    w.u8(if override_redirect { 1 } else { 0 });
    w.pad(11);
    w.into_vec()
}

pub fn present_complete(
    be: bool,
    seq: u16,
    present_opcode: u8,
    event_id: u32,
    window: u32,
    serial: u32,
    kind: u8,
    mode: u8,
    ust: u64,
    msc: u64,
) -> Vec<u8> {
    let mut w = Writer::with_capacity(be, 40);
    w.u8(35);
    w.u8(present_opcode);
    w.u16(seq);
    w.u32(2);
    w.u16(PRESENT_COMPLETE_TYPE);
    w.u8(kind);
    w.u8(mode);
    w.u32(event_id);
    w.u32(window);
    w.u32(serial);
    w.u64(ust);
    w.u64(msc);
    w.into_vec()
}

pub fn present_idle(
    be: bool,
    seq: u16,
    present_opcode: u8,
    event_id: u32,
    window: u32,
    serial: u32,
    pixmap: u32,
    idle_fence: u32,
) -> Vec<u8> {
    let mut w = Writer::with_capacity(be, 32);
    w.u8(35);
    w.u8(present_opcode);
    w.u16(seq);
    w.u32(0);
    w.u16(PRESENT_IDLE_TYPE);
    w.u16(0);
    w.u32(event_id);
    w.u32(window);
    w.u32(serial);
    w.u32(pixmap);
    w.u32(idle_fence);
    w.into_vec()
}