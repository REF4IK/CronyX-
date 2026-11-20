//! Windows, window attributes and properties (port of `Window.java`).

use std::collections::HashMap;

use crate::atoms::Atoms;

pub const FLAG_X: u32 = 1 << 0;
pub const FLAG_Y: u32 = 1 << 1;
pub const FLAG_WIDTH: u32 = 1 << 2;
pub const FLAG_HEIGHT: u32 = 1 << 3;
pub const FLAG_BORDER_WIDTH: u32 = 1 << 4;
pub const FLAG_SIBLING: u32 = 1 << 5;
pub const FLAG_STACK_MODE: u32 = 1 << 6;

pub const ATTR_BACKGROUND_PIXMAP: u32 = 1 << 0;
pub const ATTR_BACKGROUND_PIXEL: u32 = 1 << 1;
pub const ATTR_BORDER_PIXMAP: u32 = 1 << 2;
pub const ATTR_BORDER_PIXEL: u32 = 1 << 3;
pub const ATTR_BIT_GRAVITY: u32 = 1 << 4;
pub const ATTR_WIN_GRAVITY: u32 = 1 << 5;
pub const ATTR_BACKING_STORE: u32 = 1 << 6;
pub const ATTR_BACKING_PLANES: u32 = 1 << 7;
pub const ATTR_BACKING_PIXEL: u32 = 1 << 8;
pub const ATTR_OVERRIDE_REDIRECT: u32 = 1 << 9;
pub const ATTR_SAVE_UNDER: u32 = 1 << 10;
pub const ATTR_EVENT_MASK: u32 = 1 << 11;
pub const ATTR_DO_NOT_PROPAGATE: u32 = 1 << 12;
pub const ATTR_COLORMAP: u32 = 1 << 13;
pub const ATTR_CURSOR: u32 = 1 << 14;

pub const CLASS_COPY_FROM_PARENT: u16 = 0;
pub const CLASS_INPUT_OUTPUT: u16 = 1;
pub const CLASS_INPUT_ONLY: u16 = 2;

pub const MAP_UNMAPPED: u8 = 0;
pub const MAP_UNVIEWABLE: u8 = 1;
pub const MAP_VIEWABLE: u8 = 2;

pub const STACK_ABOVE: u32 = 0;
pub const STACK_BELOW: u32 = 1;
pub const STACK_TOP_IF: u32 = 2;
pub const STACK_BOTTOM_IF: u32 = 3;
pub const STACK_OPPOSITE: u32 = 4;

#[derive(Clone, Copy, PartialEq, Eq)]
pub enum Format {
    ByteArray = 8,
    ShortArray = 16,
    IntArray = 32,
}

impl Format {
    pub fn from_value(v: u8) -> Option<Self> {
        match v {
            8 => Some(Format::ByteArray),
            16 => Some(Format::ShortArray),
            32 => Some(Format::IntArray),
            _ => None,
        }
    }

    pub fn value(self) -> u8 {
        self as u8
    }

    pub fn unit(self) -> usize {
        (self as usize) / 8
    }
}

#[derive(Clone)]
pub struct Property {
    pub name: u32,
    pub type_: u32,
    pub format: Format,
    pub data: Vec<u8>,
}

impl Property {
    pub fn get_int(&self, index: usize) -> Option<i32> {
        let off = index.checked_mul(4)?;
        let b = self.data.get(off..off + 4)?;
        Some(i32::from_le_bytes([b[0], b[1], b[2], b[3]]))
    }

    pub fn get_long(&self, index: usize) -> Option<i64> {
        let off = index.checked_mul(8)?;
        let b = self.data.get(off..off + 8)?;
        let mut a = [0u8; 8];
        a.copy_from_slice(b);
        Some(i64::from_le_bytes(a))
    }

    pub fn to_text(&self, atoms: &Atoms) -> String {
        match atoms.name(self.type_) {
            Some("UTF8_STRING") => {
                let end = self.data.iter().position(|&b| b == 0).unwrap_or(self.data.len());
                String::from_utf8_lossy(&self.data[..end]).into_owned()
            }
            Some("STRING") => {
                let end = self.data.iter().position(|&b| b == 0).unwrap_or(self.data.len());
                crate::proto::latin1_string(&self.data[..end])
            }
            Some("ATOM") => self
                .get_int(0)
                .and_then(|v| atoms.name(v as u32))
                .unwrap_or("")
                .to_string(),
            _ => {
                let unit = self.format.unit().max(1);
                let count = self.data.len() / unit;
                let mut out = String::new();
                for i in 0..count {
                    if i > 0 {
                        out.push(',');
                    }
                    let off = i * unit;
                    match self.format {
                        Format::ByteArray => out.push_str(&(self.data[off] as i8).to_string()),
                        Format::ShortArray => {
                            let v = i16::from_le_bytes([self.data[off], self.data[off + 1]]);
                            out.push_str(&v.to_string());
                        }
                        Format::IntArray => {
                            let v = i32::from_le_bytes([
                                self.data[off],
                                self.data[off + 1],
                                self.data[off + 2],
                                self.data[off + 3],
                            ]);
                            out.push_str(&v.to_string());
                        }
                    }
                }
                out
            }
        }
    }
}

pub struct WindowAttributes {
    pub background_pixel: u32,
    pub backing_pixel: i32,
    pub backing_planes: i32,
    pub backing_store: u8,
    pub bit_gravity: u8,
    pub cursor: u32,
    pub do_not_propagate_mask: u32,
    pub event_mask: u32,
    pub mapped: bool,
    pub override_redirect: bool,
    pub save_under: bool,
    pub enabled: bool,
    pub win_gravity: u8,
    pub window_class: u16,
}

impl WindowAttributes {
    pub fn new() -> Self {
        Self {
            background_pixel: 0,
            backing_pixel: 0,
            backing_planes: 1,
            backing_store: 0,
            bit_gravity: 5, // CENTER
            cursor: 0,
            do_not_propagate_mask: 0,
            event_mask: 0,
            mapped: false,
            override_redirect: false,
            save_under: false,
            enabled: true,
            win_gravity: 5, // CENTER
            window_class: CLASS_INPUT_OUTPUT,
        }
    }
}

pub struct Window {
    pub id: u32,
    pub x: i32,
    pub y: i32,
    pub width: i32,
    pub height: i32,
    pub border_width: i32,
    pub content: Option<u32>,
    pub parent: Option<u32>,
    pub origin: Option<u32>,
    pub attributes: WindowAttributes,
    pub properties: HashMap<u32, Property>,
    pub children: Vec<u32>,
    pub depth: u8,
    pub visual: u32,
    /// Content currently backed by an AHB (DRI3/Present).
    pub content_gpu: bool,
    pub dirty_content: bool,
    pub last_content_ns: u64,
}

impl Window {
    pub fn is_input_output(&self) -> bool {
        self.content.is_some()
    }

    pub fn is_application_window(&self, atoms: &Atoms) -> bool {
        let group = self
            .properties
            .get(&atoms.get_id("WM_HINTS").unwrap_or(0))
            .and_then(|p| p.get_int(8))
            .unwrap_or(0);
        self.attributes.mapped
            && group as u32 == self.id
            && self.width > 1
            && self.height > 1
    }

    pub fn get_property(&self, atom: u32) -> Option<&Property> {
        self.properties.get(&atom)
    }

    pub fn name(&self, atoms: &Atoms) -> String {
        self.properties
            .get(&atoms.get_id("WM_NAME").unwrap_or(0))
            .map(|p| p.to_text(atoms))
            .unwrap_or_default()
    }

    pub fn class_name(&self, atoms: &Atoms) -> String {
        self.properties
            .get(&atoms.get_id("WM_CLASS").unwrap_or(0))
            .map(|p| p.to_text(atoms))
            .unwrap_or_default()
    }

    pub fn process_id(&self, atoms: &Atoms) -> i32 {
        self.properties
            .get(&atoms.get_id("_NET_WM_PID").unwrap_or(0))
            .and_then(|p| p.get_int(0))
            .unwrap_or(0)
    }

    pub fn handle(&self, atoms: &Atoms) -> i64 {
        self.properties
            .get(&atoms.get_id("_NET_WM_HWND").unwrap_or(0))
            .and_then(|p| p.get_long(0))
            .unwrap_or(0)
    }

    pub fn wm_hints_value(&self, atoms: &Atoms, index: usize) -> i32 {
        self.properties
            .get(&atoms.get_id("WM_HINTS").unwrap_or(0))
            .and_then(|p| p.get_int(index))
            .unwrap_or(0)
    }
}