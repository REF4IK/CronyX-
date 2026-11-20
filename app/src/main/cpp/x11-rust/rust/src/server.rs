//! Server state, window tree, request dispatch and callbacks (port of
//! `XServer.java`, `WindowManager.java`, `XClientRequestHandler.java` and
//! `requests/*.java`).

use std::collections::HashMap;
use std::sync::{Arc, Condvar, Mutex, MutexGuard};
use std::time::{Duration, Instant};

use crate::atoms::Atoms;
use crate::bridge::Bridge;
use crate::conn::{self, ClientInfo};
use crate::drawable::{Drawable, MappedMem, Mem};
use crate::events;
use crate::gc::Gc;
use crate::input::{self, Cursor, CursorState, Grab, Keyboard, Pointer};
use crate::proto::{
    bad_alloc, bad_id, bad_match, bad_value, bad_window, error_reply, Reader, XResult,
};
use crate::window::*;

pub const ROOT_ID: u32 = 3;
const MAX_CLIENTS: usize = 128;
const CONTENT_COALESCE_NS: u64 = 8_000_000;

#[derive(Clone, Copy, PartialEq, Eq)]
pub struct Visual {
    pub id: u32,
    pub displayable: bool,
    pub depth: u8,
    pub bits_per_rgb: u8,
    pub red: u32,
    pub green: u32,
    pub blue: u32,
}

#[derive(Clone)]
pub enum Callback {
    WindowCreated {
        id: u32,
        parent: i32,
        x: i32,
        y: i32,
        width: i32,
        height: i32,
        depth: i32,
        input_output: bool,
        override_redirect: bool,
    },
    WindowDestroyed(u32),
    WindowMapped(u32),
    WindowUnmapped(u32),
    WindowGeometry {
        id: u32,
        x: i32,
        y: i32,
        width: i32,
        height: i32,
    },
    WindowBuffer {
        id: u32,
        width: i32,
        height: i32,
    },
    WindowContent(u32),
    WindowMetadata {
        id: u32,
        name: String,
        class: String,
        pid: i32,
        hwnd: i64,
        group: i32,
    },
    WindowPresent {
        id: u32,
        pixmap: u32,
        fd: i32,
        peer: i32,
        width: i32,
        height: i32,
        x_off: i32,
        y_off: i32,
    },
    WindowCpu(u32),
    CursorChanged {
        window: u32,
        cursor: u32,
        hot_x: i32,
        hot_y: i32,
        width: i32,
        height: i32,
        visible: bool,
    },
    Pointer {
        x: i32,
        y: i32,
    },
    Focus(u32),
}

#[derive(Clone, Copy, PartialEq, Eq)]
pub enum Resource {
    Window(u32),
    Pixmap(u32),
    Gc(u32),
    Cursor(u32),
}

pub struct Selection {
    pub owner: Option<u32>,
    pub client: Option<u32>,
}

pub struct ShmSegment {
    pub ptr: *mut u8,
    pub len: usize,
    pub owner: u32,
}

unsafe impl Send for ShmSegment {}

impl ShmSegment {
    pub fn slice(&self) -> &[u8] {
        unsafe { std::slice::from_raw_parts(self.ptr, self.len) }
    }

    pub fn unmap(&self) {
        unsafe {
            libc::munmap(self.ptr as *mut libc::c_void, self.len);
        }
    }
}

#[derive(Clone)]
pub struct PendingIdle {
    pub window: u32,
    pub pixmap: u32,
    pub serial: u32,
    pub idle_fence: u32,
    pub fire_ns: u64,
}

#[derive(Clone)]
pub struct PresentEvent {
    pub window: u32,
    pub client: u32,
    pub mask: u32,
}

pub struct State {
    pub screen_w: i32,
    pub screen_h: i32,
    pub screen_depth: u8,
    pub root_id: u32,
    pub root_visual: u32,
    pub visuals: Vec<Visual>,
    pub atoms: Atoms,
    pub windows: HashMap<u32, Window>,
    pub drawables: HashMap<u32, Drawable>,
    pub pixmaps: HashMap<u32, u32>,
    pub gcs: HashMap<u32, Gc>,
    pub cursors: HashMap<u32, Cursor>,
    pub clients: HashMap<u32, Arc<ClientInfo>>,
    pub listeners: HashMap<u32, HashMap<u32, u32>>,
    pub resources: HashMap<u32, Vec<Resource>>,
    pub resource_ids: ResourceIds,
    pub pointer: Pointer,
    pub keyboard: Keyboard,
    pub grab: Grab,
    pub focus: Option<u32>,
    pub focus_revert: u8,
    pub relative_mouse: bool,
    pub grabbed_server: Option<u32>,
    pub selections: HashMap<u32, Selection>,
    pub shm: HashMap<u32, ShmSegment>,
    pub fences: HashMap<u32, bool>,
    pub fence_owner: HashMap<u32, u32>,
    pub present_events: HashMap<u32, PresentEvent>,
    pub pending_idles: Vec<PendingIdle>,
    pub window_next_idle: HashMap<u32, u64>,
    pub fps_limit: u32,
    pub req_be: bool,
    pub pending: Vec<Callback>,
    pub outbox: Vec<Vec<u8>>,
    pub post_delete: Vec<(u32, u32)>,
    pub retired_buffers: Vec<Vec<u8>>,
    pub retired_mappings: Vec<MappedMem>,
    pub retired_ahb: Vec<crate::drawable::AhbMem>,
    pub last_cursor: Option<CursorState>,
    pub bridge: Option<Arc<Bridge>>,
    uid_next: u32,
}

pub struct ResourceIds {
    mask: u32,
    bases: Vec<u32>,
}

impl ResourceIds {
    pub fn new(max_clients: usize) -> Self {
        let mut clients_bits = u32::BITS - (max_clients as u32).leading_zeros();
        if (max_clients as u32).is_power_of_two() {
            clients_bits -= 1;
        }
        let base = 29u32.saturating_sub(clients_bits);
        let mask = (1u32 << base) - 1;
        let bases = (1..max_clients as u32).map(|i| i << base).collect();
        Self { mask, bases }
    }

    pub fn get(&mut self) -> Option<u32> {
        if self.bases.is_empty() {
            None
        } else {
            Some(self.bases.remove(0))
        }
    }

    pub fn free(&mut self, base: u32) {
        self.bases.push(base);
    }

    pub fn is_in_interval(&self, value: u32, base: u32) -> bool {
        (value | self.mask) == (base | self.mask)
    }
}

#[cfg(test)]
mod resource_id_tests {
    use super::ResourceIds;

    #[test]
    fn matches_java_resource_ids() {
        let ids = ResourceIds::new(128);
        assert_eq!(ids.mask, 0x3f_ffff);
        assert_eq!(ids.bases.first().copied(), Some(0x40_0000));
    }
}

impl Drop for State {
    fn drop(&mut self) {
        for cb in self.pending.drain(..) {
            if let Callback::WindowPresent { fd, peer, .. } = cb {
                if fd >= 0 {
                    unsafe { libc::close(fd) };
                }
                if peer >= 0 {
                    unsafe { libc::close(peer) };
                }
            }
        }
    }
}

impl State {
    pub fn new(width: i32, height: i32, depth: i32) -> Option<Self> {
        let width = width.clamp(1, 16384);
        let height = height.clamp(1, 16384);
        let depth = if depth == 24 { 24 } else { 32 };
        let visuals = vec![
            Visual {
                id: 1,
                displayable: true,
                depth,
                bits_per_rgb: 24,
                red: 0x00ff_0000,
                green: 0x0000_ff00,
                blue: 0x0000_00ff,
            },
            Visual {
                id: 2,
                displayable: false,
                depth: 1,
                bits_per_rgb: 1,
                red: 0,
                green: 0,
                blue: 0,
            },
        ];
        let root_drawable = Drawable::new_cpu(ROOT_ID, width, height, depth, 1)?;
        let mut drawables = HashMap::new();
        drawables.insert(ROOT_ID, root_drawable);
        let mut windows = HashMap::new();
        let mut root = Window {
            id: ROOT_ID,
            x: 0,
            y: 0,
            width,
            height,
            border_width: 0,
            content: Some(ROOT_ID),
            parent: None,
            origin: None,
            attributes: WindowAttributes::new(),
            properties: HashMap::new(),
            children: Vec::new(),
            depth,
            visual: 1,
            content_gpu: false,
            dirty_content: false,
            last_content_ns: 0,
        };
        root.attributes.mapped = true;
        windows.insert(ROOT_ID, root);
        let mut atoms = Atoms::new();
        let atom = atoms.intern("RESOURCE_MANAGER");
        let ty = atoms.get_id("STRING").unwrap_or(31);
        if let Some(w) = windows.get_mut(&ROOT_ID) {
            w.properties.insert(
                atom,
                Property {
                    name: atom,
                    type_: ty,
                    format: Format::ByteArray,
                    data: b"Xcursor.size:\t20\nXcursor.theme:\tdmz\nXcursor.theme_core:\ttrue\n".to_vec(),
                },
            );
        }
        Some(Self {
            screen_w: width,
            screen_h: height,
            screen_depth: depth,
            root_id: ROOT_ID,
            root_visual: 1,
            visuals,
            atoms,
            windows,
            drawables,
            pixmaps: HashMap::new(),
            gcs: HashMap::new(),
            cursors: HashMap::new(),
            clients: HashMap::new(),
            listeners: HashMap::new(),
            resources: HashMap::new(),
            resource_ids: ResourceIds::new(MAX_CLIENTS),
            pointer: Pointer::new(),
            keyboard: Keyboard::new(),
            grab: Grab::new(),
            focus: None,
            focus_revert: 0,
            relative_mouse: false,
            grabbed_server: None,
            selections: HashMap::new(),
            shm: HashMap::new(),
            fences: HashMap::new(),
            fence_owner: HashMap::new(),
            present_events: HashMap::new(),
            pending_idles: Vec::new(),
            window_next_idle: HashMap::new(),
            fps_limit: 0,
            req_be: false,
            pending: Vec::new(),
            outbox: Vec::new(),
            post_delete: Vec::new(),
            retired_buffers: Vec::new(),
            retired_mappings: Vec::new(),
            retired_ahb: Vec::new(),
            last_cursor: None,
            bridge: None,
            uid_next: 1,
        })
    }

    pub fn id_mask(&self) -> u32 {
        self.resource_ids.mask
    }

    pub fn queue(&mut self, cb: Callback) {
        self.pending.push(cb);
    }

    pub fn reply(&mut self, bytes: Vec<u8>) {
        if bytes.len() >= 4 {
            self.outbox.push(bytes);
        }
    }

    pub fn finish(&mut self) {
        let mut switched = Vec::new();
        for (id, w) in self.windows.iter() {
            if w.content_gpu {
                if let Some(cid) = w.content {
                    if self.drawables.get(&cid).map(|d| d.cpu_drawn).unwrap_or(false) {
                        switched.push(*id);
                    }
                }
            }
        }
        for id in switched {
            if let Some(w) = self.windows.get_mut(&id) {
                w.content_gpu = false;
            }
            self.queue(Callback::WindowCpu(id));
        }
        for d in self.drawables.values_mut() {
            d.cpu_drawn = false;
        }
        self.refresh_cursor_state();
    }

    pub fn cleanup(&mut self) {
        for m in self.retired_mappings.drain(..) {
            m.unmap();
        }
        for ahb in self.retired_ahb.drain(..) {
            ahb.release();
        }
        for (_, seg) in self.shm.drain() {
            seg.unmap();
        }
        for (_, d) in self.drawables.drain() {
            if let Mem::Mapped(m) = d.mem {
                m.unmap();
            } else if let Mem::Ahb(ahb) = d.mem {
                ahb.release();
            }
        }
    }

    // ------------------------------------------------------------------
    // Resources / drawables
    // ------------------------------------------------------------------

    pub fn contains_resource_id(&self, id: u32) -> bool {
        self.windows.contains_key(&id)
            || self.drawables.contains_key(&id)
            || self.gcs.contains_key(&id)
            || self.pixmaps.contains_key(&id)
            || self.cursors.contains_key(&id)
    }

    pub fn create_drawable(&mut self, id: u32, width: i32, height: i32, depth: u8) -> Option<u32> {
        if id != 0 && self.drawables.contains_key(&id) {
            return None;
        }
        let visual = self
            .visuals
            .iter()
            .find(|v| v.depth == depth)
            .map(|v| v.id)
            .unwrap_or(self.root_visual);
        let d = Drawable::new_cpu(id, width, height, depth, visual)?;
        if id != 0 {
            self.drawables.insert(id, d);
        }
        Some(id)
    }

    pub fn create_drawable_visual(&mut self, id: u32, width: i32, height: i32, depth: u8, visual: u32) -> Option<u32> {
        if id != 0 && self.drawables.contains_key(&id) {
            return None;
        }
        let d = Drawable::new_cpu(id, width, height, depth, visual)?;
        if id != 0 {
            self.drawables.insert(id, d);
        }
        Some(id)
    }

    pub fn replace_drawable(&mut self, id: u32, drawable: Drawable) {
        if let Some(mut old) = self.drawables.remove(&id) {
            self.retire_mem(&mut old);
        }
        self.drawables.insert(id, drawable);
    }

    pub fn retire_mem(&mut self, d: &mut Drawable) {
        // shortcut: old buffers/mappings live until nativeDestroy because Java
        // may still read them; upgrade with refcount/generation.
        let mem = std::mem::replace(&mut d.mem, Mem::Cpu(Vec::new()));
        match mem {
            Mem::Cpu(v) => {
                if !v.is_empty() {
                    self.retired_buffers.push(v);
                }
            }
            Mem::Mapped(m) => self.retired_mappings.push(m),
            Mem::Ahb(ahb) => self.retired_ahb.push(ahb),
        }
    }

    pub fn remove_drawable(&mut self, id: u32) {
        if let Some(mut d) = self.drawables.remove(&id) {
            self.retire_mem(&mut d);
        }
    }

    pub fn register_resource(&mut self, uid: u32, r: Resource) {
        self.resources.entry(uid).or_default().push(r);
    }

    pub fn unregister_resource(&mut self, r: Resource) {
        for list in self.resources.values_mut() {
            list.retain(|x| !same_resource(*x, r));
        }
    }

    // ------------------------------------------------------------------
    // Event delivery
    // ------------------------------------------------------------------

    pub fn has_listener_for(&self, window: u32, bit: u32) -> bool {
        self.listeners
            .get(&window)
            .map(|m| m.values().any(|mask| mask & bit != 0))
            .unwrap_or(false)
    }

    pub fn event_mask_for_client(&self, window: u32, uid: u32) -> u32 {
        self.listeners
            .get(&window)
            .and_then(|m| m.get(&uid))
            .copied()
            .unwrap_or(0)
    }

    pub fn set_event_listener(&mut self, window: u32, uid: u32, mask: u32) {
        if mask == 0 {
            if let Some(m) = self.listeners.get_mut(&window) {
                m.remove(&uid);
                if m.is_empty() {
                    self.listeners.remove(&window);
                }
            }
        } else {
            self.listeners.entry(window).or_default().insert(uid, mask);
        }
    }

    pub fn all_event_masks(&self, window: u32) -> u32 {
        self.listeners
            .get(&window)
            .map(|m| m.values().fold(0, |a, b| a | b))
            .unwrap_or(0)
    }

    pub fn remove_client_listeners(&mut self, uid: u32) {
        for m in self.listeners.values_mut() {
            m.remove(&uid);
        }
        self.listeners.retain(|_, m| !m.is_empty());
    }

    fn deliver<F>(&self, window: u32, require: u32, intersect: Option<u32>, only: Option<u32>, f: F)
    where
        F: Fn(u16, bool) -> Vec<u8>,
    {
        let Some(map) = self.listeners.get(&window) else {
            return;
        };
        for (&uid, &mask) in map {
            if let Some(only) = only {
                if only != uid {
                    continue;
                }
            }
            if require != 0 && mask & require == 0 {
                continue;
            }
            if let Some(m) = intersect {
                if mask & m == 0 {
                    continue;
                }
            }
            if let Some(client) = self.clients.get(&uid) {
                let (seq, be) = client.seq_be();
                let bytes = f(seq, be);
                client.send(&bytes);
            }
        }
    }

    pub fn send_event_bit<F>(&self, window: u32, bit: u32, f: F)
    where
        F: Fn(u16, bool) -> Vec<u8>,
    {
        self.deliver(window, bit, None, None, f);
    }

    pub fn send_event_intersect<F>(&self, window: u32, mask: u32, f: F)
    where
        F: Fn(u16, bool) -> Vec<u8>,
    {
        self.deliver(window, 0, Some(mask), None, f);
    }

    pub fn send_event_all<F>(&self, window: u32, f: F)
    where
        F: Fn(u16, bool) -> Vec<u8>,
    {
        self.deliver(window, 0, None, None, f);
    }

    pub fn send_event_bit_for_client<F>(&self, window: u32, bit: u32, uid: u32, f: F)
    where
        F: Fn(u16, bool) -> Vec<u8>,
    {
        self.deliver(window, bit, None, Some(uid), f);
    }

    pub fn send_event_intersect_for_client<F>(&self, window: u32, mask: u32, uid: u32, f: F)
    where
        F: Fn(u16, bool) -> Vec<u8>,
    {
        self.deliver(window, 0, Some(mask), Some(uid), f);
    }

    pub fn send_event_to_client<F>(&self, uid: u32, f: F)
    where
        F: Fn(u16, bool) -> Vec<u8>,
    {
        if let Some(c) = self.clients.get(&uid) {
            let (seq, be) = c.seq_be();
            c.send(&f(seq, be));
        }
    }

    pub fn notify_create(&self, parent: u32, window: u32) {
        let Some(w) = self.windows.get(&window) else { return };
        let (x, y, wd, ht, border, over) = (w.x, w.y, w.width, w.height, w.border_width, w.attributes.override_redirect);
        self.send_event_bit(parent, events::SUBSTRUCTURE_NOTIFY, |seq, be| {
            events::create_notify(be, seq, parent, window, x, y, wd, ht, border, over)
        });
    }

    pub fn notify_destroy(&self, window: u32, parent: Option<u32>) {
        self.send_event_bit(window, events::STRUCTURE_NOTIFY, |seq, be| {
            events::destroy_notify(be, seq, window, window)
        });
        if let Some(parent) = parent {
            self.send_event_bit(parent, events::SUBSTRUCTURE_NOTIFY, |seq, be| {
                events::destroy_notify(be, seq, parent, window)
            });
        }
    }

    pub fn notify_map(&self, window: u32, parent: u32) {
        let over = self
            .windows
            .get(&window)
            .map(|w| w.attributes.override_redirect)
            .unwrap_or(false);
        self.send_event_bit(window, events::STRUCTURE_NOTIFY, |seq, be| {
            events::map_notify(be, seq, window, window, over)
        });
        self.send_event_bit(parent, events::SUBSTRUCTURE_NOTIFY, |seq, be| {
            events::map_notify(be, seq, parent, window, over)
        });
    }

    pub fn notify_unmap(&self, window: u32, parent: u32) {
        self.send_event_bit(window, events::STRUCTURE_NOTIFY, |seq, be| {
            events::unmap_notify(be, seq, window, window)
        });
        self.send_event_bit(parent, events::SUBSTRUCTURE_NOTIFY, |seq, be| {
            events::unmap_notify(be, seq, parent, window)
        });
    }

    pub fn notify_expose(&self, window: u32) {
        let Some(w) = self.windows.get(&window) else { return };
        let (wd, ht) = (w.width, w.height);
        self.send_event_bit(window, events::EXPOSURE, |seq, be| {
            events::expose(be, seq, window, 0, 0, wd, ht)
        });
    }

    pub fn notify_property(&self, window: u32, atom: u32, deleted: bool) {
        let ts = input::now_ms();
        self.send_event_bit(window, events::PROPERTY_CHANGE, |seq, be| {
            events::property_notify(be, seq, window, atom, ts, deleted)
        });
    }

    pub fn queue_window_created(&mut self, id: u32) {
        let Some(w) = self.windows.get(&id) else { return };
        let parent = match w.parent {
            Some(p) => p as i32,
            None => -1,
        };
        self.pending.push(Callback::WindowCreated {
            id,
            parent,
            x: w.x,
            y: w.y,
            width: w.width,
            height: w.height,
            depth: w.depth as i32,
            input_output: w.content.is_some(),
            override_redirect: w.attributes.override_redirect,
        });
    }

    pub fn queue_metadata(&mut self, window: u32) {
        let Some(w) = self.windows.get(&window) else { return };
        let name = w.name(&self.atoms);
        let class = w.class_name(&self.atoms);
        let pid = w.process_id(&self.atoms);
        let hwnd = w.handle(&self.atoms);
        let group = w.wm_hints_value(&self.atoms, 8);
        self.pending.push(Callback::WindowMetadata {
            id: window,
            name,
            class,
            pid,
            hwnd,
            group,
        });
    }

    // ------------------------------------------------------------------
    // Window tree helpers
    // ------------------------------------------------------------------

    pub fn window(&self, id: u32) -> Option<&Window> {
        self.windows.get(&id)
    }

    pub fn window_enabled(&self, id: u32) -> bool {
        self.windows.get(&id).map(|w| w.attributes.enabled).unwrap_or(false)
    }

    pub fn root_point_to_local(&self, window: u32, x: i32, y: i32) -> (i32, i32) {
        let (mut x, mut y) = (x, y);
        let mut cur = Some(window);
        let mut guard = 0;
        while let Some(id) = cur {
            guard += 1;
            if guard > 256 {
                break;
            }
            let Some(w) = self.windows.get(&id) else { break };
            x -= w.x;
            y -= w.y;
            cur = w.parent;
        }
        (x, y)
    }

    pub fn local_point_to_root(&self, window: u32, x: i32, y: i32) -> (i32, i32) {
        let (mut x, mut y) = (x, y);
        let mut cur = Some(window);
        let mut guard = 0;
        while let Some(id) = cur {
            guard += 1;
            if guard > 256 {
                break;
            }
            let Some(w) = self.windows.get(&id) else { break };
            x += w.x;
            y += w.y;
            cur = w.parent;
        }
        (x, y)
    }

    pub fn contains_point(&self, window: u32, x: i32, y: i32) -> bool {
        let Some(w) = self.windows.get(&window) else { return false };
        let (lx, ly) = self.root_point_to_local(window, x, y);
        lx >= 0 && ly >= 0 && lx < w.width && ly < w.height
    }

    pub fn child_by_coords(&self, window: u32, x: i32, y: i32) -> Option<u32> {
        let w = self.windows.get(&window)?;
        for child in w.children.iter().rev() {
            if let Some(c) = self.windows.get(child) {
                if c.attributes.mapped && self.contains_point(*child, x, y) {
                    return Some(*child);
                }
            }
        }
        None
    }

    pub fn find_point_window(&self, x: i32, y: i32) -> Option<u32> {
        let root = self.windows.get(&self.root_id)?;
        if !root.attributes.mapped || !self.contains_point(self.root_id, x, y) {
            return None;
        }
        let mut cur = self.root_id;
        let mut guard = 0;
        loop {
            guard += 1;
            if guard > 256 {
                return Some(cur);
            }
            match self.child_by_coords(cur, x, y) {
                Some(c) => cur = c,
                None => return Some(cur),
            }
        }
    }

    pub fn is_ancestor_of(&self, a: u32, b: u32) -> bool {
        if a == b {
            return false;
        }
        let mut cur = self.windows.get(&b).and_then(|w| w.parent);
        let mut guard = 0;
        while let Some(id) = cur {
            guard += 1;
            if guard > 256 {
                return false;
            }
            if id == a {
                return true;
            }
            cur = self.windows.get(&id).and_then(|w| w.parent);
        }
        false
    }

    pub fn get_ancestor_with_event_id(&self, start: u32, bit: u32, end: Option<u32>) -> Option<u32> {
        let mut cur = Some(start);
        let mut guard = 0;
        while let Some(id) = cur {
            guard += 1;
            if guard > 256 {
                return None;
            }
            if self.has_listener_for(id, bit) {
                return Some(id);
            }
            if Some(id) == end {
                return None;
            }
            let w = self.windows.get(&id)?;
            if w.attributes.do_not_propagate_mask & bit != 0 {
                return None;
            }
            cur = w.parent;
        }
        None
    }

    pub fn get_ancestor_with_mask(&self, start: u32, mask: u32) -> Option<u32> {
        let mut cur = Some(start);
        let mut guard = 0;
        while let Some(id) = cur {
            guard += 1;
            if guard > 256 {
                return None;
            }
            if self.listeners.get(&id).map(|m| m.values().any(|x| x & mask != 0)).unwrap_or(false) {
                return Some(id);
            }
            let w = self.windows.get(&id)?;
            if w.attributes.do_not_propagate_mask & mask != 0 {
                return None;
            }
            cur = w.parent;
        }
        None
    }

    pub fn map_state(&self, id: u32) -> u8 {
        let Some(w) = self.windows.get(&id) else { return MAP_UNMAPPED };
        if !w.attributes.mapped {
            return MAP_UNMAPPED;
        }
        let mut cur = w.parent;
        let mut guard = 0;
        while let Some(pid) = cur {
            guard += 1;
            if guard > 256 {
                break;
            }
            let Some(p) = self.windows.get(&pid) else { break };
            if !p.attributes.mapped {
                return MAP_UNVIEWABLE;
            }
            cur = p.parent;
        }
        MAP_VIEWABLE
    }

    pub fn first_button_listener(&self, window: u32) -> Option<(u32, u32)> {
        let m = self.listeners.get(&window)?;
        m.iter()
            .filter(|(_, mask)| **mask & events::BUTTON_PRESS != 0)
            .min_by_key(|(uid, _)| **uid)
            .map(|(uid, mask)| (*uid, *mask))
    }

    pub fn previous_sibling(&self, id: u32) -> Option<u32> {
        let w = self.windows.get(&id)?;
        let parent = self.windows.get(&w.parent?)?;
        let idx = parent.children.iter().position(|c| *c == id)?;
        if idx > 0 {
            Some(parent.children[idx - 1])
        } else {
            None
        }
    }

    pub fn move_child_above(&mut self, child: u32, sibling: Option<u32>) {
        let Some(parent_id) = self.windows.get(&child).and_then(|w| w.parent) else { return };
        let Some(parent) = self.windows.get_mut(&parent_id) else { return };
        parent.children.retain(|c| *c != child);
        if let Some(sib) = sibling {
            if let Some(idx) = parent.children.iter().position(|c| *c == sib) {
                parent.children.insert(idx + 1, child);
                return;
            }
        }
        parent.children.push(child);
    }

    pub fn move_child_below(&mut self, child: u32, sibling: Option<u32>) {
        let Some(parent_id) = self.windows.get(&child).and_then(|w| w.parent) else { return };
        let Some(parent) = self.windows.get_mut(&parent_id) else { return };
        parent.children.retain(|c| *c != child);
        if let Some(sib) = sibling {
            if let Some(idx) = parent.children.iter().position(|c| *c == sib) {
                parent.children.insert(idx, child);
                return;
            }
        }
        parent.children.insert(0, child);
    }

    pub fn bring_to_front(&mut self, id: u32) {
        let Some(parent) = self.windows.get(&id).and_then(|w| w.parent) else { return };
        let Some(p) = self.windows.get_mut(&parent) else { return };
        p.children.retain(|c| *c != id);
        p.children.push(id);
    }

    // ------------------------------------------------------------------
    // Focus
    // ------------------------------------------------------------------

    pub fn set_focus_state(&mut self, new: Option<u32>, revert: u8) {
        let old = self.focus;
        self.focus = new;
        self.focus_revert = revert;
        if old == new {
            return;
        }
        if let Some(o) = old {
            self.send_event_bit(o, events::FOCUS_CHANGE, |seq, be| {
                events::focus_event(be, seq, 9, 3, o, 0)
            });
        }
        if let Some(n) = new {
            self.send_event_bit(n, events::FOCUS_CHANGE, |seq, be| {
                events::focus_event(be, seq, 10, 3, n, 0)
            });
        }
        self.pending.push(Callback::Focus(new.unwrap_or(0)));
    }

    pub fn revert_focus(&mut self) {
        let new = match self.focus_revert {
            1 => Some(self.root_id),
            2 => self.focus.and_then(|f| self.windows.get(&f).and_then(|w| w.parent)),
            _ => None,
        };
        let revert = self.focus_revert;
        self.set_focus_state(new, revert);
    }

    // ------------------------------------------------------------------
    // Damage / cursor
    // ------------------------------------------------------------------

    pub fn touch_window(&mut self, drawable_id: u32) {
        if let Some(w) = self.windows.get_mut(&drawable_id) {
            if w.content == Some(drawable_id) {
                w.dirty_content = true;
            }
        }
    }

    pub fn take_dirty_content(&mut self, now: u64) -> Vec<u32> {
        let mut out = Vec::new();
        for (id, w) in self.windows.iter_mut() {
            if w.dirty_content
                && !w.content_gpu
                && now.saturating_sub(w.last_content_ns) >= CONTENT_COALESCE_NS
            {
                w.dirty_content = false;
                w.last_content_ns = now;
                out.push(*id);
            }
        }
        out
    }

    pub fn queue_content(&mut self, ids: Vec<u32>) {
        for id in ids {
            self.pending.push(Callback::WindowContent(id));
        }
    }

    // ------------------------------------------------------------------
    // Window management
    // ------------------------------------------------------------------

    pub fn create_window(
        &mut self,
        id: u32,
        parent_id: u32,
        x: i32,
        y: i32,
        width: i32,
        height: i32,
        window_class: u16,
        visual_id: u32,
        mut depth: u8,
        origin: u32,
    ) -> XResult<()> {
        crate::log::info(&format!(
            "create_window id={id} parent={parent_id} {width}x{height} class={window_class}"
        ));
        if self.contains_resource_id(id) {
            return Err(bad_id(id));
        }
        let parent = self.windows.get(&parent_id).ok_or_else(|| bad_window(parent_id))?;
        if width <= 0 || height <= 0 || width > 32767 || height > 32767 {
            return Err(bad_value(width));
        }
        let is_io;
        match window_class {
            CLASS_COPY_FROM_PARENT => {
                is_io = parent.is_input_output();
                if is_io && depth == 0 {
                    depth = parent.depth;
                }
            }
            CLASS_INPUT_OUTPUT => {
                if !parent.is_input_output() {
                    return Err(bad_match());
                }
                is_io = true;
                if depth == 0 {
                    depth = parent.depth;
                }
            }
            CLASS_INPUT_ONLY => {
                is_io = false;
            }
            _ => return Err(bad_value(window_class as i32)),
        }
        let (content, visual, depth) = if is_io {
            let visual = if visual_id == 0 {
                parent.visual
            } else {
                self.visuals
                    .iter()
                    .find(|v| v.id == visual_id && v.displayable)
                    .map(|v| v.id)
                    .ok_or_else(bad_match)?
            };
            if depth == 0 {
                depth = self.visuals.iter().find(|v| v.id == visual).map(|v| v.depth).unwrap_or(depth);
            }
            let vis_depth = self.visuals.iter().find(|v| v.id == visual).map(|v| v.depth).unwrap_or(0);
            if depth != vis_depth {
                return Err(bad_match());
            }
            if self.drawables.contains_key(&id) {
                return Err(bad_id(id));
            }
            let d = Drawable::new_cpu(id, width, height, depth, visual).ok_or_else(bad_alloc)?;
            self.drawables.insert(id, d);
            (Some(id), visual, depth)
        } else {
            (None, 0, 0)
        };
        let parent_visual = parent.visual;
        let mut w = Window {
            id,
            x,
            y,
            width,
            height,
            border_width: 0,
            content,
            parent: Some(parent_id),
            origin: Some(origin),
            attributes: WindowAttributes::new(),
            properties: HashMap::new(),
            children: Vec::new(),
            depth,
            visual: if is_io { visual } else { parent_visual },
            content_gpu: false,
            dirty_content: false,
            last_content_ns: 0,
        };
        w.attributes.window_class = window_class;
        self.windows.insert(id, w);
        if let Some(p) = self.windows.get_mut(&parent_id) {
            p.children.push(id);
        }
        Ok(())
    }

    pub fn unmap_window(&mut self, id: u32) {
        if id == self.root_id {
            return;
        }
        let Some(w) = self.windows.get(&id) else { return };
        if !w.attributes.mapped {
            return;
        }
        let parent = w.parent;
        if let Some(w) = self.windows.get_mut(&id) {
            w.attributes.mapped = false;
        }
        if let Some(p) = parent {
            self.notify_unmap(id, p);
        }
        if self.focus == Some(id) {
            self.revert_focus();
        }
        self.drain_present_window(id);
        if self.grab.window == Some(id) {
            self.deactivate_pointer_grab();
        }
        self.pending.push(Callback::WindowUnmapped(id));
    }

    pub fn map_window(&mut self, id: u32) {
        let Some(w) = self.windows.get(&id) else { return };
        if w.attributes.mapped {
            return;
        }
        let Some(parent_id) = w.parent else { return };
        let override_redirect = w.attributes.override_redirect;
        let redirected = self.has_listener_for(parent_id, events::SUBSTRUCTURE_REDIRECT) && !override_redirect;
        if redirected {
            self.send_event_bit(parent_id, events::SUBSTRUCTURE_REDIRECT, |seq, be| {
                events::map_request(be, seq, parent_id, id)
            });
            return;
        }
        if let Some(w) = self.windows.get_mut(&id) {
            w.attributes.mapped = true;
        }
        self.notify_map(id, parent_id);
        self.notify_expose(id);
        self.pending.push(Callback::WindowMapped(id));
        self.queue_metadata(id);
        self.desktop_set_focused_window(id);
    }

    pub fn map_sub_windows(&mut self, id: u32) {
        let children = self.windows.get(&id).map(|w| w.children.clone()).unwrap_or_default();
        for c in children {
            self.map_sub_windows(c);
        }
        self.map_window(id);
    }

    pub fn destroy_window(&mut self, id: u32) {
        crate::log::info(&format!("destroy_window id={id}"));
        if id == self.root_id {
            return;
        }
        if !self.windows.contains_key(&id) {
            return;
        }
        self.unmap_window(id);
        self.remove_subtree(id);
    }

    fn remove_subtree(&mut self, id: u32) {
        let children = self.windows.get(&id).map(|w| w.children.clone()).unwrap_or_default();
        for c in children {
            self.remove_subtree(c);
        }
        let Some(w) = self.windows.get(&id) else { return };
        let parent = w.parent;
        let content = w.content;
        let was_focused = self.focus == Some(id);
        let revert = self.focus_revert;
        let focus_target = if was_focused {
            match revert {
                1 => Some(self.root_id),
                2 => parent,
                _ => None,
            }
        } else {
            None
        };
        self.notify_destroy(id, parent);
        self.drain_present_window(id);
        self.present_events.retain(|_, e| e.window != id);
        for sel in self.selections.values_mut() {
            if sel.owner == Some(id) {
                sel.owner = None;
            }
        }
        self.windows.remove(&id);
        if let Some(p) = parent {
            if let Some(p) = self.windows.get_mut(&p) {
                p.children.retain(|c| *c != id);
            }
        }
        if let Some(cid) = content {
            self.remove_drawable(cid);
        }
        self.listeners.remove(&id);
        self.unregister_resource(Resource::Window(id));
        self.pending.push(Callback::WindowDestroyed(id));
        if was_focused {
            self.focus = None;
            self.set_focus_state(focus_target, revert);
        }
        if self.grab.window == Some(id) {
            self.deactivate_pointer_grab();
        }
    }

    pub fn change_geometry(&mut self, id: u32, x: i32, y: i32, width: i32, height: i32) -> XResult<()> {
        if width <= 0 || height <= 0 || width > 32767 || height > 32767 {
            return Err(bad_value(width));
        }
        let Some(w) = self.windows.get(&id) else { return Err(bad_window(id)) };
        let mut resized = w.width != width || w.height != height;
        if resized && self.has_listener_for(id, events::RESIZE_REDIRECT) {
            let (ow, oh) = (w.width, w.height);
            self.send_event_bit(id, events::RESIZE_REDIRECT, |seq, be| {
                events::resize_request(be, seq, id, width, height)
            });
            let _ = (ow, oh);
            resized = false;
        }
        let is_io = w.content.is_some();
        let old_visual = w.visual;
        let old_depth = w.depth;
        let mapped = w.attributes.mapped;
        let was_gpu = w.content_gpu;
        let new_w = width;
        let new_h = height;
        if resized && is_io {
            if was_gpu {
                if let Some(w) = self.windows.get_mut(&id) {
                    w.content_gpu = false;
                    w.dirty_content = false;
                }
            }
            let new_drawable = Drawable::new_cpu(id, new_w, new_h, old_depth, old_visual).ok_or_else(bad_alloc)?;
            self.replace_drawable(id, new_drawable);
            if let Some(w) = self.windows.get_mut(&id) {
                w.dirty_content = false;
            }
            self.pending.push(Callback::WindowBuffer {
                id,
                width: new_w,
                height: new_h,
            });
            if was_gpu {
                self.pending.push(Callback::WindowCpu(id));
            }
        }
        let (ox, oy) = self.windows.get(&id).map(|w| (w.x, w.y)).unwrap_or((0, 0));
        if resized || ox != x || oy != y {
            if let Some(w) = self.windows.get_mut(&id) {
                w.x = x;
                w.y = y;
                w.width = new_w;
                w.height = new_h;
            }
            self.pending.push(Callback::WindowGeometry {
                id,
                x,
                y,
                width: new_w,
                height: new_h,
            });
        }
        if resized && is_io && mapped {
            self.notify_expose(id);
        }
        Ok(())
    }

    #[allow(clippy::too_many_arguments)]
    pub fn configure_window(
        &mut self,
        id: u32,
        x: i32,
        y: i32,
        width: i32,
        height: i32,
        border_width: i32,
        sibling: Option<u32>,
        stack_mode: Option<u32>,
        value_mask: u32,
    ) -> XResult<()> {
        let Some(w) = self.windows.get(&id) else { return Err(bad_window(id)) };
        let Some(parent_id) = w.parent else { return Ok(()) };
        let override_redirect = w.attributes.override_redirect;
        let redirected = self.has_listener_for(parent_id, events::SUBSTRUCTURE_REDIRECT) && !override_redirect;
        if redirected {
            let sib = sibling.unwrap_or(0);
            self.send_event_bit(parent_id, events::SUBSTRUCTURE_REDIRECT, |seq, be| {
                events::configure_request(
                    be,
                    seq,
                    parent_id,
                    id,
                    sib,
                    x,
                    y,
                    width,
                    height,
                    border_width,
                    stack_mode.unwrap_or(STACK_ABOVE),
                    value_mask,
                )
            });
            return Ok(());
        }
        self.change_geometry(id, x, y, width, height)?;
        if let Some(w) = self.windows.get_mut(&id) {
            w.border_width = border_width;
        }
        if let Some(mode) = stack_mode {
            match mode {
                STACK_ABOVE | STACK_TOP_IF => self.move_child_above(id, sibling),
                STACK_BELOW | STACK_BOTTOM_IF => self.move_child_below(id, sibling),
                STACK_OPPOSITE => self.move_child_above(id, sibling),
                _ => self.move_child_above(id, sibling),
            }
        }
        let above = self.previous_sibling(id).unwrap_or(0);
        let over = override_redirect;
        self.send_event_bit(id, events::STRUCTURE_NOTIFY, |seq, be| {
            events::configure_notify(be, seq, id, id, above, x, y, width, height, border_width, over)
        });
        self.send_event_bit(parent_id, events::SUBSTRUCTURE_NOTIFY, |seq, be| {
            events::configure_notify(be, seq, parent_id, id, above, x, y, width, height, border_width, over)
        });
        Ok(())
    }

    pub fn reparent_window(&mut self, id: u32, new_parent: u32, x: i32, y: i32) -> XResult<()> {
        if id == self.root_id || id == new_parent {
            return Err(bad_match());
        }
        if !self.windows.contains_key(&id) {
            return Err(bad_window(id));
        }
        if !self.windows.contains_key(&new_parent) {
            return Err(bad_window(new_parent));
        }
        if self.is_ancestor_of(id, new_parent) {
            return Err(bad_match());
        }
        let old_parent = self.windows.get(&id).and_then(|w| w.parent);
        if let Some(old) = old_parent {
            if let Some(p) = self.windows.get_mut(&old) {
                p.children.retain(|c| *c != id);
            }
        }
        if let Some(w) = self.windows.get_mut(&id) {
            w.parent = Some(new_parent);
            w.x = x;
            w.y = y;
        }
        if let Some(p) = self.windows.get_mut(&new_parent) {
            p.children.push(id);
        }
        let over = self
            .windows
            .get(&id)
            .map(|w| w.attributes.override_redirect)
            .unwrap_or(false);
        self.send_event_bit(id, events::STRUCTURE_NOTIFY, |seq, be| {
            events::reparent_notify(be, seq, id, id, new_parent, x, y, over)
        });
        if let Some(old) = old_parent {
            self.send_event_bit(old, events::SUBSTRUCTURE_NOTIFY, |seq, be| {
                events::reparent_notify(be, seq, old, id, new_parent, x, y, over)
            });
        }
        self.send_event_bit(new_parent, events::SUBSTRUCTURE_NOTIFY, |seq, be| {
            events::reparent_notify(be, seq, new_parent, id, new_parent, x, y, over)
        });
        Ok(())
    }

    // ------------------------------------------------------------------
    // Attributes / properties
    // ------------------------------------------------------------------

    pub fn update_window_attributes(&mut self, id: u32, mask: u32, r: &mut Reader, uid: u32) -> XResult<()> {
        if mask >> 15 != 0 {
            return Err(bad_value(mask as i32));
        }
        for bit in 0..15 {
            let flag = 1u32 << bit;
            if mask & flag == 0 {
                continue;
            }
            match bit {
                0 | 2 | 13 => {
                    r.skip(4)?;
                }
                1 => {
                    let color = r.u32()? & 0x00ff_ffff;
                    let mut filled = None;
                    if let Some(w) = self.windows.get_mut(&id) {
                        w.attributes.background_pixel = color;
                        filled = w.content;
                        if let Some(cid) = w.content {
                            if let Some(d) = self.drawables.get_mut(&cid) {
                                d.fill_all(color);
                            }
                        }
                    }
                    if let Some(cid) = filled {
                        self.touch_window(cid);
                    }
                }
                3 => {
                    r.skip(4)?;
                }
                4 => {
                    let v = r.u32()?;
                    if v > 10 {
                        return Err(bad_value(v as i32));
                    }
                    if let Some(w) = self.windows.get_mut(&id) {
                        w.attributes.bit_gravity = v as u8;
                    }
                }
                5 => {
                    let v = r.u32()?;
                    if v > 10 {
                        return Err(bad_value(v as i32));
                    }
                    if let Some(w) = self.windows.get_mut(&id) {
                        w.attributes.win_gravity = v as u8;
                    }
                }
                6 => {
                    let v = r.u32()?;
                    if v > 2 {
                        return Err(bad_value(v as i32));
                    }
                    if let Some(w) = self.windows.get_mut(&id) {
                        w.attributes.backing_store = v as u8;
                    }
                }
                7 => {
                    let v = r.u32()?;
                    if let Some(w) = self.windows.get_mut(&id) {
                        w.attributes.backing_planes = v as i32;
                    }
                }
                8 => {
                    let v = r.u32()?;
                    if let Some(w) = self.windows.get_mut(&id) {
                        w.attributes.backing_pixel = v as i32;
                    }
                }
                9 => {
                    let v = r.u32()? != 0;
                    if let Some(w) = self.windows.get_mut(&id) {
                        w.attributes.override_redirect = v;
                    }
                }
                10 => {
                    let v = r.u32()? != 0;
                    if let Some(w) = self.windows.get_mut(&id) {
                        w.attributes.save_under = v;
                    }
                }
                11 => {
                    let v = r.u32()?;
                    if let Some(w) = self.windows.get_mut(&id) {
                        w.attributes.event_mask = v;
                    }
                }
                12 => {
                    let v = r.u32()?;
                    if let Some(w) = self.windows.get_mut(&id) {
                        w.attributes.do_not_propagate_mask = v;
                    }
                }
                14 => {
                    let mut cursor = r.u32()?;
                    if cursor != 0 && !self.cursors.contains_key(&cursor) {
                        // Java leaves an unknown cursor id as None instead of raising.
                        cursor = 0;
                    }
                    if let Some(w) = self.windows.get_mut(&id) {
                        w.attributes.cursor = cursor;
                    }
                    self.refresh_cursor_state();
                }
                _ => {
                    let _ = uid;
                }
            }
        }
        Ok(())
    }

    pub fn can_select_for(&self, event_bit: u32, window: u32, uid: u32) -> bool {
        let Some(w) = self.windows.get(&window) else { return false };
        if w.attributes.event_mask & event_bit == 0 {
            return true;
        }
        let mine = self.event_mask_for_client(window, uid) & event_bit != 0;
        !(self.has_listener_for(window, event_bit) && !mine)
    }

    pub fn modify_property(
        &mut self,
        window: u32,
        atom: u32,
        type_: u32,
        format: Format,
        mode: u8,
        data: &[u8],
    ) -> XResult<bool> {
        let Some(w) = self.windows.get_mut(&window) else { return Err(bad_window(window)) };
        let existing = w.properties.get(&atom);
        let modified = match existing {
            None => {
                w.properties.insert(atom, Property {
                    name: atom,
                    type_,
                    format,
                    data: data.to_vec(),
                });
                true
            }
            Some(p) if mode == 0 => {
                if p.format == format {
                    if let Some(p) = w.properties.get_mut(&atom) {
                        p.data = data.to_vec();
                    }
                } else {
                    w.properties.insert(atom, Property {
                        name: atom,
                        type_,
                        format,
                        data: data.to_vec(),
                    });
                }
                true
            }
            Some(p) if p.format == format && p.type_ == type_ && (mode == 1 || mode == 2) => {
                if let Some(p) = w.properties.get_mut(&atom) {
                    let old = std::mem::take(&mut p.data);
                    if mode == 1 {
                        let mut v = Vec::with_capacity(data.len() + old.len());
                        v.extend_from_slice(data);
                        v.extend_from_slice(&old);
                        p.data = v;
                    } else {
                        let mut v = old;
                        v.extend_from_slice(data);
                        p.data = v;
                    }
                }
                true
            }
            _ => false,
        };
        if !modified {
            return Ok(false);
        }
        self.notify_property(window, atom, false);
        self.maybe_metadata(window, atom);
        Ok(true)
    }

    pub fn delete_property(&mut self, window: u32, atom: u32) -> XResult<()> {
        let Some(w) = self.windows.get_mut(&window) else { return Err(bad_window(window)) };
        let _existed = w.properties.remove(&atom).is_some();
        self.notify_property(window, atom, true);
        self.maybe_metadata(window, atom);
        Ok(())
    }

    fn maybe_metadata(&mut self, window: u32, atom: u32) {
        let tracked = ["WM_NAME", "WM_CLASS", "WM_HINTS", "_NET_WM_PID", "_NET_WM_HWND"];
        if let Some(name) = self.atoms.name(atom) {
            if tracked.contains(&name) {
                self.queue_metadata(window);
            }
        }
    }

    // ------------------------------------------------------------------
    // Cursors
    // ------------------------------------------------------------------

    pub fn free_cursor(&mut self, id: u32) {
        self.free_cursor_state(id);
        self.unregister_resource(Resource::Cursor(id));
    }

    pub fn free_pixmap(&mut self, id: u32) {
        self.drain_present_pixmap(id);
        self.pixmaps.remove(&id);
        self.remove_drawable(id);
        self.unregister_resource(Resource::Pixmap(id));
    }

    pub fn free_gc(&mut self, id: u32) {
        self.gcs.remove(&id);
        self.unregister_resource(Resource::Gc(id));
    }

    // ------------------------------------------------------------------
    // Present helpers (used by ext::present)
    // ------------------------------------------------------------------

    pub fn drain_present_window(&mut self, window: u32) {
        let due: Vec<PendingIdle> = self
            .pending_idles
            .iter()
            .filter(|p| p.window == window)
            .cloned()
            .collect();
        self.pending_idles.retain(|p| p.window != window);
        self.window_next_idle.remove(&window);
        for p in due {
            self.send_present_idle(&p);
        }
    }

    pub fn drain_present_pixmap(&mut self, pixmap: u32) {
        let due: Vec<PendingIdle> = self
            .pending_idles
            .iter()
            .filter(|p| p.pixmap == pixmap)
            .cloned()
            .collect();
        self.pending_idles.retain(|p| p.pixmap != pixmap);
        for p in due {
            self.send_present_idle(&p);
        }
    }

    pub fn send_present_idle(&mut self, p: &PendingIdle) {
        if p.idle_fence != 0 {
            if let Some(v) = self.fences.get_mut(&p.idle_fence) {
                *v = true;
            }
        }
        let window = p.window;
        let serial = p.serial;
        let pixmap = p.pixmap;
        let idle_fence = p.idle_fence;
        let subscribers: Vec<(u32, u32)> = self
            .present_events
            .iter()
            .filter(|(_, e)| e.window == window && e.mask & events::PRESENT_IDLE_MASK != 0)
            .map(|(id, e)| (*id, e.client))
            .collect();
        for (event_id, client) in subscribers {
            self.send_event_to_client(client, |seq, be| {
                events::present_idle(be, seq, 153, event_id, window, serial, pixmap, idle_fence)
            });
        }
    }

    pub fn send_present_complete(
        &mut self,
        window: u32,
        serial: u32,
        kind: u8,
        mode: u8,
        ust: u64,
        msc: u64,
    ) {
        let subscribers: Vec<(u32, u32)> = self
            .present_events
            .iter()
            .filter(|(_, e)| e.window == window && e.mask & events::PRESENT_COMPLETE_MASK != 0)
            .map(|(id, e)| (*id, e.client))
            .collect();
        for (event_id, client) in subscribers {
            self.send_event_to_client(client, |seq, be| {
                events::present_complete(be, seq, 153, event_id, window, serial, kind, mode, ust, msc)
            });
        }
    }

    pub fn pacer_wake(&self) {
        crate::server::wake_pacer();
    }
}

fn same_resource(a: Resource, b: Resource) -> bool {
    match (a, b) {
        (Resource::Window(x), Resource::Window(y)) => x == y,
        (Resource::Pixmap(x), Resource::Pixmap(y)) => x == y,
        (Resource::Gc(x), Resource::Gc(y)) => x == y,
        (Resource::Cursor(x), Resource::Cursor(y)) => x == y,
        _ => false,
    }
}

// ----------------------------------------------------------------------
// Inner: shared handle / threading glue
// ----------------------------------------------------------------------

#[derive(Default)]
pub struct Threads {
    pub epoll: Option<std::thread::JoinHandle<()>>,
    pub ticker: Option<std::thread::JoinHandle<()>>,
    pub pacer: Option<std::thread::JoinHandle<()>>,
}

pub struct Inner {
    pub state: Mutex<State>,
    pub bridge: Mutex<Option<Arc<Bridge>>>,
    pub running: std::sync::atomic::AtomicBool,
    pub stop_fd: std::sync::atomic::AtomicI32,
    pub pacer_mutex: Mutex<()>,
    pub pacer_cv: Condvar,
    pub threads: Mutex<Threads>,
}

pub struct ServerHandle {
    pub inner: Arc<Inner>,
}

static PACER_HUB: Mutex<Option<Arc<Inner>>> = Mutex::new(None);

pub fn set_pacer_hub(inner: Option<Arc<Inner>>) {
    if let Ok(mut g) = PACER_HUB.lock() {
        // Only used to wake whichever server exists; one server per process per contract.
        *g = inner;
    }
}

pub fn wake_pacer() {
    if let Ok(g) = PACER_HUB.lock() {
        if let Some(inner) = g.as_ref() {
            inner.pacer_cv.notify_all();
        }
    }
}

pub fn now_ns() -> u64 {
    let mut ts: libc::timespec = unsafe { std::mem::zeroed() };
    if unsafe { libc::clock_gettime(libc::CLOCK_MONOTONIC, &mut ts) } == 0 {
        (ts.tv_sec as u64)
            .saturating_mul(1_000_000_000)
            .saturating_add(ts.tv_nsec as u64)
    } else {
        0
    }
}

impl Inner {
    pub fn new(state: State) -> Self {
        Self {
            state: Mutex::new(state),
            bridge: Mutex::new(None),
            running: std::sync::atomic::AtomicBool::new(false),
            stop_fd: std::sync::atomic::AtomicI32::new(-1),
            pacer_mutex: Mutex::new(()),
            pacer_cv: Condvar::new(),
            threads: Mutex::new(Threads::default()),
        }
    }

    pub fn lock_state(&self) -> MutexGuard<'_, State> {
        match self.state.lock() {
            Ok(g) => g,
            Err(e) => e.into_inner(),
        }
    }

    pub fn setup_reply(&self, base: u32, be: bool) -> Vec<u8> {
        let st = self.lock_state();
        let mask = st.all_event_masks(st.root_id);
        conn::setup_reply_bytes(
            be,
            base,
            st.id_mask(),
            st.root_id,
            st.root_visual,
            st.screen_w,
            st.screen_h,
            st.screen_depth,
            mask,
        )
    }

    pub fn accept_client(&self, fd: i32) -> Option<Arc<ClientInfo>> {
        let mut st = self.lock_state();
        let base = st.resource_ids.get()?;
        let uid = st.uid_next;
        st.uid_next = st.uid_next.wrapping_add(1).max(1);
        let client = Arc::new(ClientInfo::new(uid, base, fd));
        st.clients.insert(uid, client.clone());
        Some(client)
    }

    pub fn disconnect(&self, uid: u32) {
        let pending = {
            let mut st = self.lock_state();
            let client = match st.clients.remove(&uid) {
                Some(c) => c,
                None => return,
            };
            {
                let mut io = match client.io.lock() {
                    Ok(v) => v,
                    Err(e) => e.into_inner(),
                };
                io.dead = true;
                while let Some(fd) = io.ancillary.pop_front() {
                    unsafe { libc::close(fd) };
                }
            }
            let list = st.resources.remove(&uid).unwrap_or_default();
            for r in list.into_iter().rev() {
                match r {
                    Resource::Window(id) => st.destroy_window(id),
                    Resource::Pixmap(id) => st.free_pixmap(id),
                    Resource::Gc(id) => st.free_gc(id),
                    Resource::Cursor(id) => st.free_cursor(id),
                }
            }
            st.remove_client_listeners(uid);
            if st.grab.client == Some(uid) {
                st.deactivate_pointer_grab();
            }
            let seg_ids: Vec<u32> = st
                .shm
                .iter()
                .filter(|(_, s)| s.owner == uid)
                .map(|(id, _)| *id)
                .collect();
            for id in seg_ids {
                if let Some(seg) = st.shm.remove(&id) {
                    seg.unmap();
                }
            }
            let fence_ids: Vec<u32> = st
                .fence_owner
                .iter()
                .filter(|(_, owner)| **owner == uid)
                .map(|(id, _)| *id)
                .collect();
            for id in fence_ids {
                st.fences.remove(&id);
                st.fence_owner.remove(&id);
            }
            st.present_events.retain(|_, e| e.client != uid);
            let live: std::collections::HashSet<u32> = st.windows.keys().copied().collect();
            st.pending_idles.retain(|p| live.contains(&p.window));
            st.resource_ids.free(client.base);
            st.finish();
            std::mem::take(&mut st.pending)
        };
        self.dispatch(pending);
    }

    pub fn handle_request(
        &self,
        client: &Arc<ClientInfo>,
        opcode: u8,
        data: u8,
        seq: u16,
        payload: &[u8],
    ) -> bool {
        let be = client.io.lock().map(|io| io.be).unwrap_or(false);
        // Sync AwaitFence must not hold the server lock while waiting.
        if opcode == 0x98 && data == 19 {
            self.handle_sync_await(client, seq, be, payload);
            return true;
        }
        let (pending, replies, error) = {
            let mut st = self.lock_state();
            st.req_be = be;
            let res = st.dispatch(client, opcode, data, payload, be);
            let pending = {
                st.finish();
                std::mem::take(&mut st.pending)
            };
            let replies = std::mem::take(&mut st.outbox);
            (pending, replies, res.err())
        };
        for mut bytes in replies {
            if bytes.len() >= 4 {
                let s = seq.to_be_bytes();
                if be {
                    bytes[2] = s[0];
                    bytes[3] = s[1];
                } else {
                    let s = seq.to_le_bytes();
                    bytes[2] = s[0];
                    bytes[3] = s[1];
                }
            }
            client.send(&bytes);
        }
        if let Some(e) = error {
            crate::log::error(&format!(
                "x11 error op={opcode} data={data} code={}",
                e.code
            ));
            client.send(&error_reply(be, seq, e.code, e.data, data, opcode));
            self.dispatch(pending);
            return true;
        }
        self.dispatch(pending);
        // Deferred actions that must run after the reply reaches the wire.
        let pending = {
            let mut st = self.lock_state();
            let actions = std::mem::take(&mut st.post_delete);
            for (window, atom) in actions {
                let _ = st.delete_property(window, atom);
            }
            st.finish();
            std::mem::take(&mut st.pending)
        };
        self.dispatch(pending);
        true
    }

    fn handle_sync_await(&self, client: &Arc<ClientInfo>, seq: u16, be: bool, payload: &[u8]) {
        let mut ids = Vec::new();
        let mut r = Reader::new(payload, be);
        while r.remaining() >= 4 && ids.len() < 65536 {
            if let Ok(id) = r.u32() {
                ids.push(id);
            }
        }
        if ids.is_empty() {
            return;
        }
        let deadline = Instant::now() + Duration::from_secs(5);
        loop {
            let mut bad = None;
            let mut triggered = false;
            {
                let st = self.lock_state();
                for &id in &ids {
                    match st.fences.get(&id) {
                        None => {
                            bad = Some(id);
                            break;
                        }
                        Some(true) => {
                            triggered = true;
                            break;
                        }
                        Some(false) => {}
                    }
                }
            }
            if let Some(id) = bad {
                client.send(&error_reply(be, seq, crate::proto::BAD_FENCE, id, 19, 0x98));
                return;
            }
            if triggered {
                return;
            }
            if Instant::now() >= deadline {
                return;
            }
            if let Ok(_g) = self.pacer_mutex.lock() {
                let _ = self
                    .pacer_cv
                    .wait_timeout(_g, Duration::from_millis(2));
            }
        }
    }

    pub fn dispatch(&self, pending: Vec<Callback>) {
        if pending.is_empty() {
            return;
        }
        let bridge = match self.bridge.lock() {
            Ok(g) => g.clone(),
            Err(e) => e.into_inner().clone(),
        };
        let Some(bridge) = bridge else {
            for cb in pending {
                if let Callback::WindowPresent { fd, peer, .. } = cb {
                    if fd >= 0 {
                        unsafe { libc::close(fd) };
                    }
                    if peer >= 0 {
                        unsafe { libc::close(peer) };
                    }
                }
            }
            return;
        };
        for cb in pending {
            let peer = if let Callback::WindowPresent { peer, .. } = &cb {
                *peer
            } else {
                -1
            };
            bridge.invoke(cb);
            // Java writes its handshake byte during the callback; the peer end
            // only has to stay open until then.
            if peer >= 0 {
                unsafe { libc::close(peer) };
            }
        }
    }
}