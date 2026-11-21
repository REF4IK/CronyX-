//! Pointer, keyboard, grabs, focus and input injection (port of `Pointer.java`,
//! `Keyboard.java`, `InputDeviceManager.java`, `GrabManager.java`, `DesktopHelper.java`).

use crate::drawable::Drawable;
use crate::events;
use crate::server::{Callback, State};

pub const MAX_BUTTONS: u8 = 7;
pub const MIN_KEYCODE: u8 = 8;
pub const MAX_KEYCODE: u8 = 255;
pub const KEYSYMS_PER_KEYCODE: u8 = 2;
pub const KEYS_COUNT: usize = 248;

pub mod key {
    pub const NONE: u8 = 0;
    pub const ESC: u8 = 9;
    pub const K1: u8 = 10;
    pub const K2: u8 = 11;
    pub const K3: u8 = 12;
    pub const K4: u8 = 13;
    pub const K5: u8 = 14;
    pub const K6: u8 = 15;
    pub const K7: u8 = 16;
    pub const K8: u8 = 17;
    pub const K9: u8 = 18;
    pub const K0: u8 = 19;
    pub const MINUS: u8 = 20;
    pub const EQUAL: u8 = 21;
    pub const BKSP: u8 = 22;
    pub const TAB: u8 = 23;
    pub const Q: u8 = 24;
    pub const W: u8 = 25;
    pub const E: u8 = 26;
    pub const R: u8 = 27;
    pub const T: u8 = 28;
    pub const Y: u8 = 29;
    pub const U: u8 = 30;
    pub const I: u8 = 31;
    pub const O: u8 = 32;
    pub const P: u8 = 33;
    pub const BRACKET_LEFT: u8 = 34;
    pub const BRACKET_RIGHT: u8 = 35;
    pub const ENTER: u8 = 36;
    pub const CTRL_L: u8 = 37;
    pub const A: u8 = 38;
    pub const S: u8 = 39;
    pub const D: u8 = 40;
    pub const F: u8 = 41;
    pub const G: u8 = 42;
    pub const H: u8 = 43;
    pub const J: u8 = 44;
    pub const K: u8 = 45;
    pub const L: u8 = 46;
    pub const SEMICOLON: u8 = 47;
    pub const APOSTROPHE: u8 = 48;
    pub const GRAVE: u8 = 49;
    pub const SHIFT_L: u8 = 50;
    pub const BACKSLASH: u8 = 51;
    pub const Z: u8 = 52;
    pub const X: u8 = 53;
    pub const C: u8 = 54;
    pub const V: u8 = 55;
    pub const B: u8 = 56;
    pub const N: u8 = 57;
    pub const M: u8 = 58;
    pub const COMMA: u8 = 59;
    pub const PERIOD: u8 = 60;
    pub const SLASH: u8 = 61;
    pub const SHIFT_R: u8 = 62;
    pub const KP_MULTIPLY: u8 = 63;
    pub const ALT_L: u8 = 64;
    pub const SPACE: u8 = 65;
    pub const CAPS_LOCK: u8 = 66;
    pub const F1: u8 = 67;
    pub const F2: u8 = 68;
    pub const F3: u8 = 69;
    pub const F4: u8 = 70;
    pub const F5: u8 = 71;
    pub const F6: u8 = 72;
    pub const F7: u8 = 73;
    pub const F8: u8 = 74;
    pub const F9: u8 = 75;
    pub const F10: u8 = 76;
    pub const NUM_LOCK: u8 = 77;
    pub const SCROLL_LOCK: u8 = 78;
    pub const KP_7: u8 = 79;
    pub const KP_8: u8 = 80;
    pub const KP_9: u8 = 81;
    pub const KP_SUBTRACT: u8 = 82;
    pub const KP_4: u8 = 83;
    pub const KP_5: u8 = 84;
    pub const KP_6: u8 = 85;
    pub const KP_ADD: u8 = 86;
    pub const KP_1: u8 = 87;
    pub const KP_2: u8 = 88;
    pub const KP_3: u8 = 89;
    pub const KP_0: u8 = 90;
    pub const KP_DEL: u8 = 91;
    pub const F11: u8 = 95;
    pub const F12: u8 = 96;
    pub const CTRL_R: u8 = 105;
    pub const KP_DIVIDE: u8 = 106;
    pub const ALT_R: u8 = 108;
    pub const HOME: u8 = 110;
    pub const UP: u8 = 111;
    pub const PRIOR: u8 = 112;
    pub const LEFT: u8 = 113;
    pub const RIGHT: u8 = 114;
    pub const END: u8 = 115;
    pub const DOWN: u8 = 116;
    pub const NEXT: u8 = 117;
    pub const INSERT: u8 = 118;
    pub const DEL: u8 = 119;
}

pub struct Pointer {
    pub x: i32,
    pub y: i32,
    pub buttons: u32,
}

impl Pointer {
    pub fn new() -> Self {
        Self {
            x: 0,
            y: 0,
            buttons: 0,
        }
    }

    pub fn button_bit(code: u8) -> u32 {
        if code >= 1 && code <= MAX_BUTTONS {
            1u32 << (code as u32 + MAX_BUTTONS as u32)
        } else {
            0
        }
    }
}

pub struct Keyboard {
    pub keysyms: [u32; KEYS_COUNT * 2],
    pub modifiers_mask: u32,
    pub pressed: Vec<u8>,
}

pub enum KeyAction {
    None,
    Press(u8, i32),
    Release(u8),
}

impl Keyboard {
    pub fn new() -> Self {
        let mut k = Self {
            keysyms: [0; KEYS_COUNT * 2],
            modifiers_mask: 0,
            pressed: Vec::new(),
        };
        k.init_keysyms();
        k
    }

    fn set_keysyms(&mut self, keycode: u8, min: u32, maj: u32) {
        let index = keycode as i32 - MIN_KEYCODE as i32;
        if index < 0 || index as usize >= KEYS_COUNT {
            return;
        }
        let index = index as usize;
        self.keysyms[index * 2] = min;
        self.keysyms[index * 2 + 1] = maj;
    }

    pub fn has_keysym(&self, keycode: u8, keysym: u32) -> bool {
        let index = keycode as i32 - MIN_KEYCODE as i32;
        if index < 0 || index as usize >= KEYS_COUNT {
            return false;
        }
        let index = index as usize;
        self.keysyms[index * 2] == keysym || self.keysyms[index * 2 + 1] == keysym
    }

    pub fn set_key_press(&mut self, keycode: u8, keysym: i32) -> KeyAction {
        if is_modifier_sticky(keycode) {
            if let Some(pos) = self.pressed.iter().position(|&k| k == keycode) {
                self.pressed.remove(pos);
                self.modifiers_mask &= !modifier_flag(keycode) as u32;
                KeyAction::Release(keycode)
            } else {
                self.pressed.push(keycode);
                self.modifiers_mask |= modifier_flag(keycode) as u32;
                KeyAction::Press(keycode, keysym)
            }
        } else if !self.pressed.iter().any(|&k| k == keycode) {
            self.pressed.push(keycode);
            if is_modifier(keycode) {
                self.modifiers_mask |= modifier_flag(keycode) as u32;
            }
            KeyAction::Press(keycode, keysym)
        } else {
            KeyAction::None
        }
    }

    pub fn set_key_release(&mut self, keycode: u8) -> KeyAction {
        if !is_modifier_sticky(keycode) {
            if let Some(pos) = self.pressed.iter().position(|&k| k == keycode) {
                self.pressed.remove(pos);
                if is_modifier(keycode) {
                    self.modifiers_mask &= !modifier_flag(keycode) as u32;
                }
                return KeyAction::Release(keycode);
            }
        }
        KeyAction::None
    }

    fn init_keysyms(&mut self) {
        use key::*;
        let table: &[(u8, u32, u32)] = &[
            (ESC, 65307, 0),
            (ENTER, 65293, 0),
            (RIGHT, 65363, 0),
            (UP, 65362, 0),
            (LEFT, 65361, 0),
            (DOWN, 65364, 0),
            (DEL, 65535, 0),
            (BKSP, 65288, 0),
            (INSERT, 65379, 0),
            (PRIOR, 65365, 0),
            (NEXT, 65366, 0),
            (HOME, 65360, 0),
            (END, 65367, 0),
            (SHIFT_L, 65505, 0),
            (SHIFT_R, 65506, 0),
            (CTRL_L, 65507, 0),
            (CTRL_R, 65508, 0),
            (ALT_L, 65511, 0),
            (ALT_R, 65512, 0),
            (TAB, 65289, 0),
            (SPACE, 32, 32),
            (A, 97, 65),
            (B, 98, 66),
            (C, 99, 67),
            (D, 100, 68),
            (E, 101, 69),
            (F, 102, 70),
            (G, 103, 71),
            (H, 104, 72),
            (I, 105, 73),
            (J, 106, 74),
            (K, 107, 75),
            (L, 108, 76),
            (M, 109, 77),
            (N, 110, 78),
            (O, 111, 79),
            (P, 112, 80),
            (Q, 113, 81),
            (R, 114, 82),
            (S, 115, 83),
            (T, 116, 84),
            (U, 117, 85),
            (V, 118, 86),
            (W, 119, 87),
            (X, 120, 88),
            (Y, 121, 89),
            (Z, 122, 90),
            (K1, 49, 33),
            (K2, 50, 64),
            (K3, 51, 35),
            (K4, 52, 36),
            (K5, 53, 37),
            (K6, 54, 94),
            (K7, 55, 38),
            (K8, 56, 42),
            (K9, 57, 40),
            (K0, 48, 41),
            (COMMA, 44, 60),
            (PERIOD, 46, 62),
            (SEMICOLON, 59, 58),
            (APOSTROPHE, 39, 34),
            (BRACKET_LEFT, 91, 123),
            (BRACKET_RIGHT, 93, 125),
            (GRAVE, 96, 126),
            (MINUS, 45, 95),
            (EQUAL, 61, 43),
            (SLASH, 47, 63),
            (BACKSLASH, 92, 124),
            (KP_DIVIDE, 65455, 65455),
            (KP_MULTIPLY, 65450, 65450),
            (KP_SUBTRACT, 65453, 65453),
            (KP_ADD, 65451, 65451),
            (KP_0, 65456, 65438),
            (KP_1, 65457, 65436),
            (KP_2, 65458, 65433),
            (KP_3, 65459, 65459),
            (KP_4, 65460, 65430),
            (KP_5, 65461, 65461),
            (KP_6, 65462, 65432),
            (KP_7, 65463, 65429),
            (KP_8, 65464, 65431),
            (KP_9, 65465, 65465),
            (KP_DEL, 65439, 0),
            (F1, 65470, 0),
            (F2, 65471, 0),
            (F3, 65472, 0),
            (F4, 65473, 0),
            (F5, 65474, 0),
            (F6, 65475, 0),
            (F7, 65476, 0),
            (F8, 65477, 0),
            (F9, 65478, 0),
            (F10, 65479, 0),
            (F11, 65480, 0),
            (F12, 65481, 0),
        ];
        for &(code, min, maj) in table {
            self.set_keysyms(code, min, maj);
        }
    }
}

pub fn is_modifier(keycode: u8) -> bool {
    matches!(
        keycode,
        key::SHIFT_L
            | key::SHIFT_R
            | key::CTRL_L
            | key::CTRL_R
            | key::ALT_L
            | key::ALT_R
            | key::CAPS_LOCK
            | key::NUM_LOCK
    )
}

pub fn modifier_flag(keycode: u8) -> u8 {
    match keycode {
        key::SHIFT_L | key::SHIFT_R => 1,
        key::CAPS_LOCK => 2,
        key::CTRL_L | key::CTRL_R => 4,
        key::ALT_L | key::ALT_R => 8,
        key::NUM_LOCK => 16,
        _ => 0,
    }
}

pub fn is_modifier_sticky(keycode: u8) -> bool {
    keycode == key::CAPS_LOCK || keycode == key::NUM_LOCK
}

#[derive(Clone)]
pub struct Cursor {
    pub id: u32,
    pub hot_x: i32,
    pub hot_y: i32,
    pub image: u32,
    pub visible: bool,
}

#[derive(Clone, Copy)]
pub struct Grab {
    pub window: Option<u32>,
    pub owner_events: bool,
    pub release_with_buttons: bool,
    pub client: Option<u32>,
    pub mask: u32,
}

impl Grab {
    pub fn new() -> Self {
        Self {
            window: None,
            owner_events: false,
            release_with_buttons: false,
            client: None,
            mask: 0,
        }
    }
}

#[derive(Clone, Copy, PartialEq, Eq)]
pub struct CursorState {
    pub window: u32,
    pub cursor: u32,
    pub hot_x: i32,
    pub hot_y: i32,
    pub width: i32,
    pub height: i32,
    pub visible: bool,
}

impl State {
    pub fn pointer_clamped(&self) -> (i32, i32) {
        (
            self.pointer.x.clamp(0, self.screen_w - 1),
            self.pointer.y.clamp(0, self.screen_h - 1),
        )
    }

    fn pointer_motion_mask(&self) -> u32 {
        let mut mask = events::POINTER_MOTION;
        if self.pointer.buttons != 0 {
            mask |= events::BUTTON_MOTION;
            if self.pointer.buttons & Pointer::button_bit(1) != 0 {
                mask |= events::BUTTON1_MOTION;
            }
            if self.pointer.buttons & Pointer::button_bit(2) != 0 {
                mask |= events::BUTTON2_MOTION;
            }
            if self.pointer.buttons & Pointer::button_bit(3) != 0 {
                mask |= events::BUTTON3_MOTION;
            }
            if self.pointer.buttons & Pointer::button_bit(4) != 0 {
                mask |= events::BUTTON4_MOTION;
            }
            if self.pointer.buttons & Pointer::button_bit(5) != 0 {
                mask |= events::BUTTON5_MOTION;
            }
        }
        mask
    }

    pub fn key_but_mask(&self) -> u32 {
        (self.pointer.buttons | self.keyboard.modifiers_mask) & 0xffff
    }

    pub fn point_window(&self) -> u32 {
        let (x, y) = self.pointer_clamped();
        self.find_point_window(x, y).unwrap_or(self.root_id)
    }

    pub fn set_pointer_position(&mut self, x: i32, y: i32) {
        // Java stores pointer coordinates in shorts.
        self.pointer.x = x as i16 as i32;
        self.pointer.y = y as i16 as i32;
        self.emit_motion(self.pointer.x, self.pointer.y);
    }

    fn emit_motion(&mut self, x: i32, y: i32) {
        let point = self.point_window();
        let mask = self.pointer_motion_mask();
        let grab = self.grab;
        let target = if grab.window.is_none() || grab.owner_events {
            self.get_ancestor_with_mask(point, mask)
        } else {
            None
        };
        let Some(event_window) = target.or(grab.window) else {
            return;
        };
        let (lx, ly) = self.root_point_to_local(event_window, x, y);
        let child = if self.is_ancestor_of(event_window, point) {
            point
        } else {
            0
        };
        let root = self.root_id;
        let state = self.key_but_mask();
        let build = |seq: u16, be: bool| {
            events::input_event(be, seq, 6, 0, now_ms(), root, event_window, child, x, y, lx, ly, state)
        };
        if let Some(grab_window) = grab.window {
            if !self.window_enabled(grab_window) {
                return;
            }
            if grab.owner_events {
                if let (Some(target), Some(client)) = (target, grab.client) {
                    self.send_event_intersect_for_client(target, mask, client, build);
                } else if grab.mask & mask != 0 {
                    if let Some(client) = grab.client {
                        self.send_event_to_client(client, build);
                    }
                }
            } else if grab.mask & mask != 0 {
                if let Some(client) = grab.client {
                    self.send_event_to_client(client, build);
                }
            }
        } else if let Some(target) = target {
            if self.window_enabled(target) {
                self.send_event_intersect(target, mask, build);
            }
        }
    }

    pub fn pointer_button(&mut self, code: u8, pressed: bool) {
        if code < 1 || code > MAX_BUTTONS {
            return;
        }
        let bit = Pointer::button_bit(code);
        let was = self.pointer.buttons & bit != 0;
        if was == pressed {
            return;
        }
        if pressed {
            self.pointer.buttons |= bit;
        } else {
            self.pointer.buttons &= !bit;
        }
        if pressed {
            self.on_pointer_button_press(code);
        } else {
            self.on_pointer_button_release(code);
        }
    }

    fn on_pointer_button_press(&mut self, code: u8) {
        self.desktop_update_focus();
        let point = self.point_window();
        if self.grab.window.is_none() {
            let found = self.get_ancestor_with_event_id(point, events::BUTTON_PRESS, None);
            if let Some(w) = found {
                self.activate_pointer_grab(w);
            }
        }
        let Some(grab_window) = self.grab.window else {
            return;
        };
        if !self.window_enabled(grab_window) {
            return;
        }
        let (x, y) = (self.pointer.x, self.pointer.y);
        let (lx, ly) = self.root_point_to_local(grab_window, x, y);
        let child = if self.is_ancestor_of(grab_window, point) {
            point
        } else {
            0
        };
        let root = self.root_id;
        let state = self.key_but_mask() & !Pointer::button_bit(code);
        self.send_event_bit(grab_window, events::BUTTON_PRESS, |seq, be| {
            events::input_event(be, seq, 4, code, now_ms(), root, grab_window, child, x, y, lx, ly, state)
        });
        self.desktop_update_focus();
    }

    fn on_pointer_button_release(&mut self, code: u8) {
        let mask = self.pointer_motion_mask();
        let point = self.point_window();
        let grab = self.grab;
        let target = if grab.window.is_none() || grab.owner_events {
            self.get_ancestor_with_mask(point, mask)
        } else {
            None
        };
        let Some(event_window) = target.or(grab.window) else {
            self.maybe_release_grab();
            return;
        };
        let (x, y) = (self.pointer.x, self.pointer.y);
        let (lx, ly) = self.root_point_to_local(event_window, x, y);
        let child = if self.is_ancestor_of(event_window, point) {
            point
        } else {
            0
        };
        let root = self.root_id;
        let state = self.key_but_mask();
        let build = |seq: u16, be: bool| {
            events::input_event(be, seq, 5, code, now_ms(), root, event_window, child, x, y, lx, ly, state)
        };
        if let Some(grab_window) = grab.window {
            if !self.window_enabled(grab_window) {
                self.maybe_release_grab();
                return;
            }
            if grab.owner_events {
                if let (Some(target), Some(client)) = (target, grab.client) {
                    self.send_event_intersect_for_client(target, mask, client, build);
                } else if grab.mask & mask != 0 {
                    if let Some(client) = grab.client {
                        self.send_event_to_client(client, build);
                    }
                }
            } else if grab.mask & mask != 0 {
                if let Some(client) = grab.client {
                    self.send_event_to_client(client, build);
                }
            }
        } else if let Some(target) = target {
            if self.window_enabled(target) {
                self.send_event_intersect(target, mask, build);
            }
        }
        self.maybe_release_grab();
    }

    fn maybe_release_grab(&mut self) {
        if self.pointer.buttons == 0 && self.grab.release_with_buttons {
            self.deactivate_pointer_grab();
        }
    }

    pub fn inject_key(&mut self, keycode: u8, keysym: i32, pressed: bool) {
        if keycode < MIN_KEYCODE || keycode > MAX_KEYCODE {
            return;
        }
        let action = if pressed {
            self.keyboard.set_key_press(keycode, keysym)
        } else {
            self.keyboard.set_key_release(keycode)
        };
        match action {
            KeyAction::Press(code, sym) => self.on_key_press(code, sym),
            KeyAction::Release(code) => self.on_key_release(code),
            KeyAction::None => {}
        }
    }

    pub fn on_key_press(&mut self, keycode: u8, keysym: i32) {
        let Some(focused) = self.focus else { return };
        let point = self.point_window();
        let mut event_window = None;
        let mut child = 0;
        if self.is_ancestor_of(focused, point) {
            event_window = self.get_ancestor_with_event_id(point, events::KEY_PRESS, Some(focused));
            if let Some(w) = event_window {
                if self.is_ancestor_of(w, point) {
                    child = point;
                }
            }
        }
        let event_window = match event_window {
            Some(w) => w,
            None => {
                if !self.has_listener_for(focused, events::KEY_PRESS) {
                    return;
                }
                focused
            }
        };
        if !self.window_enabled(event_window) {
            return;
        }
        let state = self.key_but_mask();
        let (x, y) = (self.pointer.x, self.pointer.y);
        let (lx, ly) = self.root_point_to_local(event_window, x, y);
        let root = self.root_id;
        if keysym != 0 && !self.keyboard.has_keysym(keycode, keysym as u32) {
            self.keyboard.set_keysyms_public(keycode, keysym as u32, keysym as u32);
            self.send_event_all(event_window, |seq, be| {
                events::mapping_notify(be, seq, 1, keycode, 1)
            });
        }
        self.send_event_bit(event_window, events::KEY_PRESS, |seq, be| {
            events::input_event(be, seq, 2, keycode, now_ms(), root, event_window, child, x, y, lx, ly, state)
        });
    }

    pub fn on_key_release(&mut self, keycode: u8) {
        let Some(focused) = self.focus else { return };
        let point = self.point_window();
        let mut event_window = None;
        let mut child = 0;
        if self.is_ancestor_of(focused, point) {
            event_window = self.get_ancestor_with_event_id(point, events::KEY_RELEASE, Some(focused));
            if let Some(w) = event_window {
                if self.is_ancestor_of(w, point) {
                    child = point;
                }
            }
        }
        let event_window = match event_window {
            Some(w) => w,
            None => {
                if !self.has_listener_for(focused, events::KEY_RELEASE) {
                    return;
                }
                focused
            }
        };
        if !self.window_enabled(event_window) {
            return;
        }
        let state = self.key_but_mask();
        let (x, y) = (self.pointer.x, self.pointer.y);
        let (lx, ly) = self.root_point_to_local(event_window, x, y);
        let root = self.root_id;
        self.send_event_bit(event_window, events::KEY_RELEASE, |seq, be| {
            events::input_event(be, seq, 3, keycode, now_ms(), root, event_window, child, x, y, lx, ly, state)
        });
    }

    pub fn activate_pointer_grab(&mut self, window: u32) {
        let listener = self.first_button_listener(window);
        let (client, mask) = match listener {
            Some(v) => v,
            None => return,
        };
        let owner = mask & events::OWNER_GRAB_BUTTON != 0;
        self.activate_pointer_grab_with(window, owner, mask, client, true);
    }

    pub fn activate_pointer_grab_with(&mut self, window: u32, owner: bool, mask: u32, client: u32, release_with_buttons: bool) {
        if self.grab.window.is_none() {
            let point = self.point_window();
            self.send_enter_leave_notify(point, window, 1);
        }
        self.grab = Grab {
            window: Some(window),
            owner_events: owner,
            release_with_buttons,
            client: Some(client),
            mask,
        };
    }

    pub fn deactivate_pointer_grab(&mut self) {
        if let Some(window) = self.grab.window {
            let point = self.point_window();
            self.send_enter_leave_notify(window, point, 2);
            self.grab = Grab::new();
        }
    }

    pub fn send_enter_leave_notify(&mut self, window_a: u32, window_b: u32, mode: u8) {
        if window_a == window_b {
            return;
        }
        let (x, y) = (self.pointer.x, self.pointer.y);
        let (ax, ay) = self.root_point_to_local(window_a, x, y);
        let (bx, by) = self.root_point_to_local(window_b, x, y);
        let focus = self.focus;
        let same_screen_focus = match focus {
            Some(f) => self.is_ancestor_of(window_b, f),
            None => false,
        };
        let mut detail_a = 3; // NONLINEAR
        let mut detail_b = 3;
        if self.is_ancestor_of(window_a, window_b) {
            detail_a = 0; // ANCESTOR
            detail_b = 2; // INFERIOR
        } else if self.is_ancestor_of(window_b, window_a) {
            detail_b = 0;
            detail_a = 2;
        }
        let state = self.key_but_mask();
        let root = self.root_id;
        self.send_event_bit(window_a, events::LEAVE_WINDOW, |seq, be| {
            events::pointer_window_event(be, seq, 8, detail_a, now_ms(), root, window_a, 0, x, y, ax, ay, state, mode, same_screen_focus)
        });
        self.send_event_bit(window_b, events::ENTER_WINDOW, |seq, be| {
            events::pointer_window_event(be, seq, 7, detail_b, now_ms(), root, window_b, 0, x, y, bx, by, state, mode, same_screen_focus)
        });
    }

    pub fn desktop_update_focus(&mut self) {
        let (x, y) = self.pointer_clamped();
        let child = self.find_point_window(x, y);
        let focused = self.focus;
        match child {
            None => {
                if focused != Some(self.root_id) {
                    self.set_focus_state(Some(self.root_id), 0);
                }
            }
            Some(c) => {
                if Some(c) != focused {
                    self.desktop_set_focused_window(c);
                }
            }
        }
    }

    pub fn desktop_set_focused_window(&mut self, window: u32) {
        let Some(w) = self.windows.get(&window) else { return };
        if !w.is_application_window(&self.atoms) {
            return;
        }
        let parent_is_root = w.parent == Some(self.root_id);
        let revert = if parent_is_root { 1 } else { 2 };
        self.set_focus_state(Some(window), revert);
    }

    /// Server-side pointer/focus commands from `nativeCommand`.
    pub fn command(&mut self, cmd: i32, a: i32, b: i32, c: i32, d: i32, e: i32) -> i64 {
        match cmd {
            1 => {
                let x = a.clamp(0, self.screen_w - 1);
                let y = b.clamp(0, self.screen_h - 1);
                self.set_pointer_position(x, y);
            }
            2 => {
                let mut x = self.pointer.x.wrapping_add(a);
                let mut y = self.pointer.y.wrapping_add(b);
                if !self.relative_mouse {
                    let cx = x.clamp(0, self.screen_w - 1);
                    let cy = y.clamp(0, self.screen_h - 1);
                    if cx != x || cy != y {
                        x = cx;
                        y = cy;
                        // Keep the mirrored (visible) cursor exactly at the server position.
                        self.pending.push(crate::server::Callback::Pointer { x, y });
                    }
                }
                self.set_pointer_position(x, y);
            }
            3 => {
                self.pointer_button(a as u8, b != 0);
            }
            4 => {
                self.inject_key(a as u8, b, c != 0);
            }
            5 => {
                self.relative_mouse = a != 0;
            }
            6 => {
                self.destroy_window(a as u32);
            }
            7 => {
                let id = a as u32;
                if id == 0 || !self.windows.contains_key(&id) {
                    self.set_focus_state(None, 0);
                } else {
                    self.set_focus_state(Some(id), 0);
                }
            }
            8 => {
                self.fps_limit = a.max(0) as u32;
                self.pacer_wake();
            }
            9 => {
                let id = a as u32;
                if self.windows.contains_key(&id) {
                    self.bring_to_front(id);
                    self.set_focus_state(Some(id), 0);
                }
            }
            _ => {
                let _ = (c, d, e);
            }
        }
        0
    }

    pub fn effective_cursor(&self, window: u32) -> Option<Cursor> {
        let mut cur = Some(window);
        let mut guard = 0;
        while let Some(id) = cur {
            guard += 1;
            if guard > 256 {
                break;
            }
            let Some(w) = self.windows.get(&id) else { break };
            if w.attributes.cursor != 0 {
                if let Some(c) = self.cursors.get(&w.attributes.cursor) {
                    return Some(c.clone());
                }
            }
            cur = w.parent;
        }
        None
    }

    pub fn refresh_cursor_state(&mut self) {
        let point = self.point_window();
        let state = if let Some(c) = self.effective_cursor(point) {
            let (w, h) = self
                .drawables
                .get(&c.image)
                .map(|d| (d.width, d.height))
                .unwrap_or((0, 0));
            CursorState {
                window: point,
                cursor: c.id,
                hot_x: c.hot_x,
                hot_y: c.hot_y,
                width: w,
                height: h,
                visible: c.visible,
            }
        } else {
            CursorState {
                window: point,
                cursor: 0,
                hot_x: 0,
                hot_y: 0,
                width: 0,
                height: 0,
                visible: false,
            }
        };
        if self.last_cursor != Some(state) {
            self.last_cursor = Some(state);
            self.queue(Callback::CursorChanged {
                window: state.window,
                cursor: state.cursor,
                hot_x: state.hot_x,
                hot_y: state.hot_y,
                width: state.width,
                height: state.height,
                visible: state.visible,
            });
        }
    }

    pub fn set_cursor_image(&mut self, cursor_id: u32, source: u32, mask: Option<u32>, fore: (u8, u8, u8), back: (u8, u8, u8)) {
        let Some((w, h)) = self.drawables.get(&source).map(|d| (d.width, d.height)) else {
            return;
        };
        let src = self.drawables.get(&source).and_then(|d| {
            let depth = d.depth;
            d.buffer().map(|b| (b.to_vec(), depth))
        });
        let mask_buf = mask.and_then(|id| self.drawables.get(&id).and_then(|d| d.buffer().map(|b| b.to_vec())));
        let mut image = match Drawable::new_cpu(cursor_id, w, h, 32, self.root_visual) {
            Some(d) => d,
            None => return,
        };
        let visible = match &mask_buf {
            Some(m) => m
                .chunks_exact(4)
                .any(|p| p[0] != 0 || p[1] != 0 || p[2] != 0),
            None => true,
        };
        if let (Some((src_buf, _)), Some(mask_buf), Some(dst)) = (src.as_ref(), mask_buf.as_ref(), image.buffer_mut()) {
            let count = (dst.len() / 4).min(mask_buf.len() / 4).min(src_buf.len() / 4);
            for i in 0..count {
                let m = &mask_buf[i * 4..i * 4 + 4];
                let s = &src_buf[i * 4..i * 4 + 4];
                let d = &mut dst[i * 4..i * 4 + 4];
                if m[0] != 0 || m[1] != 0 || m[2] != 0 {
                    let set = s[0] != 0 || s[1] != 0 || s[2] != 0;
                    let c = if set { fore } else { back };
                    d[0] = c.2;
                    d[1] = c.1;
                    d[2] = c.0;
                    d[3] = 0xff;
                } else {
                    d[0] = 0;
                    d[1] = 0;
                    d[2] = 0;
                    d[3] = 0;
                }
            }
        }
        self.replace_drawable(cursor_id, image);
        if let Some(c) = self.cursors.get_mut(&cursor_id) {
            c.visible = visible;
        }
        self.refresh_cursor_state();
    }

    pub fn free_cursor_state(&mut self, id: u32) {
        self.cursors.remove(&id);
        self.remove_drawable(id);
        for w in self.windows.values_mut() {
            if w.attributes.cursor == id {
                w.attributes.cursor = 0;
            }
        }
        self.refresh_cursor_state();
    }
}

pub fn now_ms() -> u32 {
    std::time::SystemTime::now()
        .duration_since(std::time::UNIX_EPOCH)
        .map(|d| d.as_millis() as u32)
        .unwrap_or(0)
}

impl Keyboard {
    pub fn set_keysyms_public(&mut self, keycode: u8, min: u32, maj: u32) {
        self.set_keysyms(keycode, min, maj);
    }
}