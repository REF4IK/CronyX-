//! Atom table, ported from `xserver/Atom.java` (same predefined order).

use std::collections::HashMap;

pub struct Atoms {
    list: Vec<String>,
    map: HashMap<String, u32>,
}

const PREDEFINED: &[&str] = &[
    "", // atom 0 is None
    "PRIMARY",
    "SECONDARY",
    "ARC",
    "ATOM",
    "BITMAP",
    "CARDINAL",
    "COLORMAP",
    "CURSOR",
    "CUT_BUFFER0",
    "CUT_BUFFER1",
    "CUT_BUFFER2",
    "CUT_BUFFER3",
    "CUT_BUFFER4",
    "CUT_BUFFER5",
    "CUT_BUFFER6",
    "CUT_BUFFER7",
    "DRAWABLE",
    "FONT",
    "INTEGER",
    "PIXMAP",
    "POINT",
    "RECTANGLE",
    "RESOURCE_MANAGER",
    "RGB_COLOR_MAP",
    "RGB_BEST_MAP",
    "RGB_BLUE_MAP",
    "RGB_DEFAULT_MAP",
    "RGB_GRAY_MAP",
    "RGB_GREEN_MAP",
    "RGB_RED_MAP",
    "STRING",
    "VISUALID",
    "WINDOW",
    "WM_COMMAND",
    "WM_HINTS",
    "WM_CLIENT_MACHINE",
    "WM_ICON_NAME",
    "WM_ICON_SIZE",
    "WM_NAME",
    "WM_NORMAL_HINTS",
    "WM_SIZE_HINTS",
    "WM_ZOOM_HINTS",
    "MIN_SPACE",
    "NORM_SPACE",
    "MAX_SPACE",
    "END_SPACE",
    "SUPERSC.LPT_X",
    "SUPERSC.LPT_Y",
    "SUBSC.LPT_X",
    "SUBSC.LPT_Y",
    "UNDERLINE_POSITION",
    "UNDERLINE_THICKNESS",
    "STRIKEOUT_ASCENT",
    "STRIKEOUT_DESCENT",
    "ITALIC_ANGLE",
    "X_HEIGHT",
    "QUAD_WIDTH",
    "WEIGHT",
    "POINT_SIZE",
    "RESOLUTION",
    "COPYRIGHT",
    "NOTICE",
    "FONT_NAME",
    "FAMILY_NAME",
    "FULL_NAME",
    "CAP_HEIGHT",
    "WM_CLASS",
    "WM_TRANSIENT_FOR",
];

impl Atoms {
    pub fn new() -> Self {
        let mut list = Vec::with_capacity(PREDEFINED.len() + 32);
        let mut map = HashMap::new();
        for (i, name) in PREDEFINED.iter().enumerate() {
            list.push((*name).to_string());
            if i > 0 {
                map.insert((*name).to_string(), i as u32);
            }
        }
        Self { list, map }
    }

    pub fn get_id(&self, name: &str) -> Option<u32> {
        self.map.get(name).copied()
    }

    pub fn intern(&mut self, name: &str) -> u32 {
        if let Some(id) = self.map.get(name) {
            return *id;
        }
        let id = self.list.len() as u32;
        let owned = name.to_string();
        self.list.push(owned.clone());
        self.map.insert(owned, id);
        id
    }

    pub fn name(&self, id: u32) -> Option<&str> {
        self.list.get(id as usize).map(|s| s.as_str())
    }

    pub fn is_valid(&self, id: u32) -> bool {
        id > 0 && (id as usize) < self.list.len()
    }
}