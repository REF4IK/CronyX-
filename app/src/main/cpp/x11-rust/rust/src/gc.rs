//! Graphics contexts (port of `xserver/GraphicsContext*.java`).

use crate::drawable::ClipRect;
use crate::proto::{bad_value, Reader, XResult};

#[derive(Clone, Copy, PartialEq, Eq)]
pub enum Function {
    Clear,
    And,
    AndReverse,
    Copy,
    AndInverted,
    NoOp,
    Xor,
    Or,
    Nor,
    Equiv,
    Invert,
    OrReverse,
    CopyInverted,
    OrInverted,
    Nand,
    Set,
}

impl Function {
    pub fn from_u32(v: u32) -> Option<Self> {
        Some(match v {
            0 => Function::Clear,
            1 => Function::And,
            2 => Function::AndReverse,
            3 => Function::Copy,
            4 => Function::AndInverted,
            5 => Function::NoOp,
            6 => Function::Xor,
            7 => Function::Or,
            8 => Function::Nor,
            9 => Function::Equiv,
            10 => Function::Invert,
            11 => Function::OrReverse,
            12 => Function::CopyInverted,
            13 => Function::OrInverted,
            14 => Function::Nand,
            15 => Function::Set,
            _ => return None,
        })
    }
}

pub struct Gc {
    pub id: u32,
    pub drawable: u32,
    pub function: Function,
    pub background: u32,
    pub foreground: u32,
    pub line_width: i32,
    pub plane_mask: u32,
    /// 0 = CLIP_BY_CHILDREN, 1 = INCLUDE_INFERIORS
    pub subwindow_mode: u8,
    pub clip_set: bool,
    pub clip: Vec<ClipRect>,
}

impl Gc {
    pub fn new(id: u32, drawable: u32) -> Self {
        Self {
            id,
            drawable,
            function: Function::Copy,
            background: 0xffffff,
            foreground: 0x000000,
            line_width: 1,
            plane_mask: 0xffff_ffff,
            subwindow_mode: 0,
            clip_set: false,
            clip: Vec::new(),
        }
    }

    pub fn clip(&self) -> Option<&[ClipRect]> {
        if self.clip_set {
            Some(&self.clip)
        } else {
            None
        }
    }

    pub fn set_clip(&mut self, rects: Vec<ClipRect>, ordering: u8) -> XResult<()> {
        if ordering > 3 {
            return Err(bad_value(ordering as i32));
        }
        self.clip = rects;
        self.clip_set = true;
        Ok(())
    }

    /// Applies a GC value mask in ascending bit order, exactly like Java.
    pub fn update(&mut self, mask: u32, r: &mut Reader) -> XResult<()> {
        if mask >> 23 != 0 {
            return Err(bad_value(mask as i32));
        }
        for bit in 0..23 {
            let flag = 1u32 << bit;
            if mask & flag == 0 {
                continue;
            }
            match bit {
                0 => {
                    let v = r.u32()?;
                    self.function = Function::from_u32(v).ok_or_else(|| bad_value(v as i32))?;
                }
                1 => self.plane_mask = r.u32()?,
                2 => self.foreground = r.u32()? & 0x00ff_ffff,
                3 => self.background = r.u32()? & 0x00ff_ffff,
                4 => self.line_width = r.i32()?,
                15 => {
                    let v = r.u32()?;
                    if v > 1 {
                        return Err(bad_value(v as i32));
                    }
                    self.subwindow_mode = v as u8;
                }
                _ => {
                    r.skip(4)?;
                }
            }
        }
        Ok(())
    }
}