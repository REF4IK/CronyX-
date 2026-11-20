//! Request handlers (port of `xserver/requests/*.java` and
//! `XClientRequestHandler.java`).

use std::sync::Arc;

use crate::conn::ClientInfo;
use crate::drawable::ClipRect;
use crate::events;
use crate::gc::Gc;
use crate::input::{self, Cursor};
use crate::proto::{
    bad_access, bad_atom, bad_drawable, bad_gc, bad_id, bad_implementation,
    bad_match, bad_pixmap, bad_value, bad_window, Reader, Writer, XResult,
};
use crate::server::{Resource, Selection, State};
use crate::window::*;

impl State {
    pub fn dispatch(
        &mut self,
        client: &Arc<ClientInfo>,
        opcode: u8,
        data: u8,
        payload: &[u8],
        be: bool,
    ) -> XResult<()> {
        let mut r = Reader::new(payload, be);
        match opcode {
            1 => self.req_create_window(client, data, &mut r),
            2 => self.req_change_window_attributes(client.uid, &mut r),
            3 => self.req_get_window_attributes(client.uid, &mut r),
            4 => {
                let id = r.u32()?;
                self.destroy_window(id);
                Ok(())
            }
            5 => self.req_destroy_sub_windows(&mut r),
            7 => self.req_reparent(&mut r),
            8 => {
                let id = r.u32()?;
                if !self.windows.contains_key(&id) {
                    return Err(bad_window(id));
                }
                self.map_window(id);
                Ok(())
            }
            9 => {
                let id = r.u32()?;
                if !self.windows.contains_key(&id) {
                    return Err(bad_window(id));
                }
                self.map_sub_windows(id);
                Ok(())
            }
            10 => {
                let id = r.u32()?;
                if !self.windows.contains_key(&id) {
                    return Err(bad_window(id));
                }
                self.unmap_window(id);
                Ok(())
            }
            12 => self.req_configure(&mut r),
            14 => self.req_get_geometry(&mut r),
            15 => self.req_query_tree(&mut r),
            16 => self.req_intern_atom(data, &mut r),
            17 => self.req_get_atom_name(&mut r),
            18 => self.req_change_property(data, &mut r),
            19 => {
                let window = r.u32()?;
                let atom = r.u32()?;
                self.delete_property(window, atom)
            }
            20 => self.req_get_property(data, &mut r),
            22 => self.req_set_selection_owner(client.uid, &mut r),
            23 => self.req_get_selection_owner(&mut r),
            25 => self.req_send_event(&mut r),
            26 => self.req_grab_pointer(client.uid, data, &mut r),
            27 => {
                let _ = r.u32();
                self.deactivate_pointer_grab();
                Ok(())
            }
            36 => {
                self.grabbed_server = Some(client.uid);
                Ok(())
            }
            37 => {
                self.grabbed_server = None;
                Ok(())
            }
            38 => self.req_query_pointer(&mut r),
            39 => {
                let _ = r.skip(r.remaining());
                let mut w = Writer::with_capacity(self.req_be, 32);
                w.u8(1);
                w.u8(0);
                w.u16(0);
                w.u32(0);
                w.pad(24);
                self.reply(w.into_vec());
                Ok(())
            }
            40 => self.req_translate(&mut r),
            41 => self.req_warp(&mut r),
            42 => self.req_set_input_focus(data, &mut r),
            43 => self.req_get_input_focus(),
            44 => {
                let mut w = Writer::with_capacity(be, 40);
                w.u8(1);
                w.u8(0);
                w.u16(0);
                w.u32(2);
                w.pad(32);
                self.reply(w.into_vec());
                Ok(())
            }
            45 => {
                let _ = r.u32();
                let len = r.u16()? as usize;
                let _ = r.skip(2);
                let pad = (4 - (len & 3)) & 3;
                let _ = r.skip(len + pad);
                Ok(())
            }
            49 => {
                let _ = r.skip(2);
                let len = r.u16()? as usize;
                let pad = (4 - (len & 3)) & 3;
                let _ = r.skip(len + pad);
                let mut w = Writer::with_capacity(be, 32);
                w.u8(1);
                w.u8(0);
                w.u16(0);
                w.u32(0);
                w.u16(0);
                w.pad(22);
                self.reply(w.into_vec());
                Ok(())
            }
            48 => {
                let _ = r.skip(r.remaining());
                let mut w = Writer::with_capacity(self.req_be, 32);
                w.u8(1);
                w.u8(0);
                w.u16(0);
                w.u32(0);
                w.i16(0);
                w.i16(0);
                w.i16(0);
                w.i16(0);
                w.i16(0);
                w.pad(14);
                self.reply(w.into_vec());
                Ok(())
            }
            52 => {
                let mut w = Writer::with_capacity(self.req_be, 32);
                w.u8(1);
                w.u8(0);
                w.u16(0);
                w.u32(0);
                w.u16(0);
                w.pad(22);
                self.reply(w.into_vec());
                Ok(())
            }
            97 => {
                let _class = r.u16()?;
                let _drawable = r.u32()?;
                let width = r.u16()?;
                let height = r.u16()?;
                let mut w = Writer::with_capacity(self.req_be, 32);
                w.u8(1);
                w.u8(0);
                w.u16(0);
                w.u32(0);
                w.u16(width);
                w.u16(height);
                w.pad(20);
                self.reply(w.into_vec());
                Ok(())
            }
            99 => {
                let mut w = Writer::with_capacity(self.req_be, 32);
                w.u8(1);
                w.u8(0);
                w.u16(0);
                w.u32(0);
                w.pad(24);
                self.reply(w.into_vec());
                Ok(())
            }
            103 => {
                let mut w = Writer::with_capacity(self.req_be, 52);
                w.u8(1);
                w.u8(1); // global auto repeat
                w.u16(0);
                w.u32(5);
                w.u32(0); // led mask
                w.u8(0);
                w.u8(0);
                w.u16(0);
                w.u16(0);
                w.pad(2);
                w.pad(32);
                self.reply(w.into_vec());
                Ok(())
            }
            105 => {
                let mut w = Writer::with_capacity(self.req_be, 32);
                w.u8(1);
                w.u8(0);
                w.u16(0);
                w.u32(0);
                w.u16(1);
                w.u16(1);
                w.u16(10);
                w.pad(18);
                self.reply(w.into_vec());
                Ok(())
            }
            83 => {
                let _ = r.u32()?;
                let mut w = Writer::with_capacity(self.req_be, 32);
                w.u8(1);
                w.u8(0);
                w.u16(0);
                w.u32(0);
                w.u16(0);
                w.pad(22);
                self.reply(w.into_vec());
                Ok(())
            }
            53 => self.req_create_pixmap(client.uid, data, &mut r),
            54 => {
                let id = r.u32()?;
                self.free_pixmap(id);
                Ok(())
            }
            55 => self.req_create_gc(client.uid, &mut r),
            56 => {
                let id = r.u32()?;
                let mask = r.u32()?;
                let Some(gc) = self.gcs.get_mut(&id) else { return Err(bad_gc(id)) };
                if mask != 0 {
                    gc.update(mask, &mut r)?;
                }
                Ok(())
            }
            59 => self.req_set_clip_rectangles(data, &mut r),
            60 => {
                let id = r.u32()?;
                self.free_gc(id);
                Ok(())
            }
            62 => self.req_copy_area(&mut r),
            63 => self.req_copy_plane(&mut r),
            61 => self.req_clear_area(&mut r),
            65 => self.req_poly_line(data, &mut r),
            66 => self.req_poly_segment(&mut r),
            67 => self.req_poly_rectangle(&mut r),
            70 => self.req_poly_fill_rectangle(&mut r),
            72 => self.req_put_image(data, &mut r),
            73 => self.req_get_image(data, &mut r),
            78 | 79 => {
                let _ = r.u32();
                Ok(())
            }
            93 => self.req_create_cursor(client.uid, &mut r),
            94 => Ok(()),
            95 => {
                let id = r.u32()?;
                if self.cursors.contains_key(&id) {
                    self.free_cursor(id);
                }
                Ok(())
            }
            98 => self.req_query_extension(&mut r),
            101 => self.req_get_keyboard_mapping(&mut r),
            104 | 107 | 115 | 127 => Ok(()),
            108 => self.req_get_screen_saver(),
            117 => self.req_get_pointer_mapping(),
            119 => self.req_get_modifier_mapping(),
            152..=156 => crate::ext::dispatch(self, client, opcode, data, &mut r, be),
            _ => Ok(()),
        }
    }

    fn req_create_window(&mut self, client: &Arc<ClientInfo>, depth: u8, r: &mut Reader) -> XResult<()> {
        let id = r.u32()?;
        let parent = r.u32()?;
        if !self.resource_ids.is_in_interval(id, client.base) {
            return Err(bad_id(id));
        }
        let x = r.i16()? as i32;
        let y = r.i16()? as i32;
        let width = r.u16()? as i32;
        let height = r.u16()? as i32;
        let border = r.u16()? as i32;
        let class = r.u16()?;
        let visual = r.u32()?;
        let mask = r.u32()?;
        self.create_window(id, parent, x, y, width, height, class, visual, depth, client.uid)?;
        if let Some(w) = self.windows.get_mut(&id) {
            w.border_width = border;
        }
        if mask != 0 {
            self.update_window_attributes(id, mask, r, client.uid)?;
        }
        let emask = self.windows.get(&id).map(|w| w.attributes.event_mask).unwrap_or(0);
        self.set_event_listener(id, client.uid, emask);
        self.register_resource(client.uid, Resource::Window(id));
        self.queue_window_created(id);
        self.notify_create(parent, id);
        Ok(())
    }

    fn req_change_window_attributes(&mut self, uid: u32, r: &mut Reader) -> XResult<()> {
        let window = r.u32()?;
        let mask = r.u32()?;
        if !self.windows.contains_key(&window) {
            return Err(bad_window(window));
        }
        if mask != 0 {
            self.update_window_attributes(window, mask, r, uid)?;
            if mask & ATTR_EVENT_MASK != 0 {
                if self.can_select_for(events::SUBSTRUCTURE_REDIRECT, window, uid)
                    && self.can_select_for(events::RESIZE_REDIRECT, window, uid)
                    && self.can_select_for(events::BUTTON_PRESS, window, uid)
                {
                    let emask = self.windows.get(&window).map(|w| w.attributes.event_mask).unwrap_or(0);
                    self.set_event_listener(window, uid, emask);
                } else {
                    return Err(bad_access());
                }
            }
        }
        Ok(())
    }

    fn req_get_window_attributes(&mut self, uid: u32, r: &mut Reader) -> XResult<()> {
        let window = r.u32()?;
        let w = self.windows.get(&window).ok_or_else(|| bad_window(window))?;
        let visual = w
            .content
            .and_then(|c| self.drawables.get(&c))
            .map(|d| d.visual)
            .unwrap_or(0);
        let class = w.attributes.window_class as u16;
        let (bitg, wing) = (w.attributes.bit_gravity, w.attributes.win_gravity);
        let (bp, bpix) = (w.attributes.backing_planes, w.attributes.backing_pixel);
        let (save, over) = (w.attributes.save_under, w.attributes.override_redirect);
        let map_state = self.map_state(window);
        let backing = w.attributes.backing_store;
        let all = self.all_event_masks(window);
        let mine = self.event_mask_for_client(window, uid);
        let dnp = w.attributes.do_not_propagate_mask;
        let mut wr = Writer::with_capacity(self.req_be, 44);
        wr.u8(1);
        wr.u8(backing);
        wr.u16(0);
        wr.u32(3);
        wr.u32(visual);
        wr.u16(class);
        wr.u8(bitg);
        wr.u8(wing);
        wr.u32(bp as u32);
        wr.u32(bpix as u32);
        wr.u8(if save { 1 } else { 0 });
        wr.u8(1);
        wr.u8(map_state);
        wr.u8(if over { 1 } else { 0 });
        wr.u32(0);
        wr.u32(all);
        wr.u32(mine);
        wr.u16(dnp as u16);
        wr.u16(0);
        self.reply(wr.into_vec());
        Ok(())
    }

    fn req_destroy_sub_windows(&mut self, r: &mut Reader) -> XResult<()> {
        let id = r.u32()?;
        if !self.windows.contains_key(&id) {
            return Err(bad_window(id));
        }
        // Java's implementation destroys the window itself; X11 semantics are
        // children only, which is what clients expect.
        let children = self.windows.get(&id).map(|w| w.children.clone()).unwrap_or_default();
        for c in children {
            self.destroy_window(c);
        }
        Ok(())
    }

    fn req_reparent(&mut self, r: &mut Reader) -> XResult<()> {
        let window = r.u32()?;
        let parent = r.u32()?;
        let x = r.i16()? as i32;
        let y = r.i16()? as i32;
        self.reparent_window(window, parent, x, y)
    }

    fn req_configure(&mut self, r: &mut Reader) -> XResult<()> {
        let window = r.u32()?;
        let mask = r.u16()? as u32;
        let _ = r.skip(2);
        let Some(w) = self.windows.get(&window) else { return Err(bad_window(window)) };
        if mask >> 7 != 0 {
            return Err(bad_value(mask as i32));
        }
        let (mut x, mut y, mut width, mut height, mut border) =
            (w.x, w.y, w.width, w.height, w.border_width);
        let mut sibling = None;
        let mut stack = None;
        for bit in 0..7 {
            if mask & (1 << bit) == 0 {
                continue;
            }
            match bit {
                0 => x = r.i32()? as i16 as i32,
                1 => y = r.i32()? as i16 as i32,
                2 => width = r.i32()? as i16 as i32,
                3 => height = r.i32()? as i16 as i32,
                4 => border = r.i32()? as i16 as i32,
                5 => {
                    let id = r.u32()?;
                    sibling = self.windows.contains_key(&id).then_some(id);
                }
                6 => {
                    let v = r.u32()?;
                    if v > 4 {
                        return Err(bad_value(v as i32));
                    }
                    stack = Some(v);
                }
                _ => {}
            }
        }
        self.configure_window(window, x, y, width, height, border, sibling, stack, mask)
    }

    fn req_get_geometry(&mut self, r: &mut Reader) -> XResult<()> {
        let drawable_id = r.u32()?;
        let Some(d) = self.drawables.get(&drawable_id) else {
            return Err(bad_drawable(drawable_id));
        };
        let (depth, dw, dh) = (d.depth, d.width, d.height);
        let (x, y, border) = self
            .windows
            .get(&drawable_id)
            .map(|w| (w.x, w.y, w.border_width))
            .unwrap_or((0, 0, 0));
        let root = self.root_id;
        let mut wr = Writer::with_capacity(self.req_be, 36);
        wr.u8(1);
        wr.u8(depth);
        wr.u16(0);
        wr.u32(0);
        wr.u32(root);
        wr.i16(x as i16);
        wr.i16(y as i16);
        wr.i16(dw as i16);
        wr.i16(dh as i16);
        wr.i16(border as i16);
        wr.pad(10);
        self.reply(wr.into_vec());
        Ok(())
    }

    fn req_query_tree(&mut self, r: &mut Reader) -> XResult<()> {
        let window = r.u32()?;
        let w = self.windows.get(&window).ok_or_else(|| bad_window(window))?;
        let parent = w.parent.unwrap_or(0);
        let children: Vec<u32> = w.children.iter().rev().copied().collect();
        let root = self.root_id;
        let mut wr = Writer::with_capacity(self.req_be, 32 + children.len() * 4);
        wr.u8(1);
        wr.u8(0);
        wr.u16(0);
        wr.u32(children.len() as u32);
        wr.u32(root);
        wr.u32(parent);
        wr.u16(children.len() as u16);
        wr.pad(14);
        for c in &children {
            wr.u32(*c);
        }
        self.reply(wr.into_vec());
        Ok(())
    }

    fn req_intern_atom(&mut self, only_if_exists: u8, r: &mut Reader) -> XResult<()> {
        let len = r.u16()? as usize;
        let _ = r.u16()?;
        let raw = r.bytes(len)?;
        let pad = (4 - (len & 3)) & 3;
        let _ = r.skip(pad);
        let name = crate::proto::latin1_string(raw);
        let id = if only_if_exists == 1 {
            match self.atoms.get_id(&name) {
                Some(id) => id,
                None => return Err(bad_atom(-1)),
            }
        } else {
            self.atoms.intern(&name)
        };
        let mut wr = Writer::with_capacity(self.req_be, 32);
        wr.u8(1);
        wr.u8(0);
        wr.u16(0);
        wr.u32(0);
        wr.u32(id);
        wr.pad(20);
        self.reply(wr.into_vec());
        Ok(())
    }

    fn req_get_atom_name(&mut self, r: &mut Reader) -> XResult<()> {
        let id = r.u32()?;
        if !self.atoms.is_valid(id) {
            return Err(bad_atom(id as i32));
        }
        let name = self.atoms.name(id).unwrap_or("").as_bytes().to_vec();
        let padded = (name.len() + 3) & !3;
        let mut wr = Writer::with_capacity(self.req_be, 32 + padded);
        wr.u8(1);
        wr.u8(0);
        wr.u16(0);
        wr.u32((padded / 4) as u32);
        wr.u16(name.len() as u16);
        wr.pad(22);
        wr.bytes(&name);
        wr.pad(padded - name.len());
        self.reply(wr.into_vec());
        Ok(())
    }

    fn req_change_property(&mut self, mode: u8, r: &mut Reader) -> XResult<()> {
        if mode > 2 {
            return Err(bad_value(mode as i32));
        }
        let window = r.u32()?;
        if !self.windows.contains_key(&window) {
            return Err(bad_window(window));
        }
        let atom = r.u32()?;
        if !self.atoms.is_valid(atom) {
            return Err(bad_atom(atom as i32));
        }
        let type_ = r.u32()?;
        let format = r.u8()?;
        let _ = r.skip(3);
        let count = r.u32()? as usize;
        let fmt = Format::from_value(format).ok_or_else(|| bad_value(format as i32))?;
        let total = count
            .checked_mul(fmt.unit())
            .ok_or_else(crate::proto::bad_length)?;
        if total > r.remaining() {
            return Err(crate::proto::bad_length());
        }
        let data = r.bytes(total)?.to_vec();
        let pad = (4 - (total & 3)) & 3;
        if pad > 0 {
            let _ = r.skip(pad);
        }
        if !self.modify_property(window, atom, type_, fmt, mode, &data)? {
            return Err(bad_match());
        }
        Ok(())
    }

    fn req_get_property(&mut self, delete: u8, r: &mut Reader) -> XResult<()> {
        let window = r.u32()?;
        if !self.windows.contains_key(&window) {
            return Err(bad_window(window));
        }
        let atom = r.u32()?;
        if !self.atoms.is_valid(atom) {
            return Err(bad_atom(atom as i32));
        }
        let type_ = r.u32()?;
        let offset = r.i32()?;
        let long_length = r.i32()?;
        let property = self
            .windows
            .get(&window)
            .and_then(|w| w.properties.get(&atom))
            .cloned();
        let mut delete_after = false;
        let mut wr = Writer::with_capacity(self.req_be, 64);
        match property {
            None => {
                wr.u8(1);
                wr.u8(0);
                wr.u16(0);
                wr.u32(0);
                wr.u32(0);
                wr.u32(0);
                wr.u32(0);
                wr.pad(12);
            }
            Some(p) if p.type_ != type_ && type_ != 0 => {
                wr.u8(1);
                wr.u8(p.format.value());
                wr.u16(0);
                wr.u32(0);
                wr.u32(p.type_);
                wr.u32(0);
                wr.u32(0);
                wr.pad(12);
            }
            Some(p) => {
                let off = (offset as i64).saturating_mul(4);
                if off < 0 || off as usize > p.data.len() {
                    return Err(bad_value(offset));
                }
                let max = (long_length as i64).saturating_mul(4);
                if max < 0 {
                    return Err(bad_value(offset));
                }
                let len = (p.data.len() - off as usize).min(max as usize);
                let bytes_after = p.data.len() - (off as usize + len);
                wr.u8(1);
                wr.u8(p.format.value());
                wr.u16(0);
                wr.u32(((len + 3) / 4) as u32);
                wr.u32(p.type_);
                wr.u32(bytes_after as u32);
                wr.u32((len / p.format.unit().max(1)) as u32);
                wr.pad(12);
                wr.bytes(&p.data[off as usize..off as usize + len]);
                let pad = (4 - (len & 3)) & 3;
                wr.pad(pad);
                if delete == 1 && bytes_after == 0 {
                    delete_after = true;
                }
            }
        }
        self.reply(wr.into_vec());
        if delete_after {
            self.post_delete.push((window, atom));
        }
        Ok(())
    }

    fn req_set_selection_owner(&mut self, uid: u32, r: &mut Reader) -> XResult<()> {
        let window = r.u32()?;
        let atom = r.u32()?;
        let timestamp = r.u32()?;
        let owner = self
            .windows
            .get(&window)
            .map(|w| w.id)
            .ok_or_else(|| bad_window(window))?;
        if !self.atoms.is_valid(atom) {
            return Err(bad_atom(atom as i32));
        }
        let (old_owner, old_client) = self
            .selections
            .get(&atom)
            .map(|s| (s.owner, s.client))
            .unwrap_or((None, None));
        if let (Some(_old), Some(client)) = (old_owner, old_client) {
            if old_client != Some(uid) {
                self.send_event_to_client(client, |seq, be| {
                    events::selection_clear(be, seq, timestamp, owner, atom)
                });
            }
        }
        let sel = self
            .selections
            .entry(atom)
            .or_insert(Selection { owner: None, client: None });
        sel.owner = Some(owner);
        sel.client = Some(uid);
        Ok(())
    }

    fn req_get_selection_owner(&mut self, r: &mut Reader) -> XResult<()> {
        let atom = r.u32()?;
        if !self.atoms.is_valid(atom) {
            return Err(bad_atom(atom as i32));
        }
        let owner = self.selections.get(&atom).and_then(|s| s.owner).unwrap_or(0);
        let mut wr = Writer::with_capacity(self.req_be, 32);
        wr.u8(1);
        wr.u8(0);
        wr.u16(0);
        wr.u32(0);
        wr.u32(owner);
        wr.pad(20);
        self.reply(wr.into_vec());
        Ok(())
    }

    fn req_send_event(&mut self, r: &mut Reader) -> XResult<()> {
        let window = r.u32()?;
        if window == 0 || window == 1 {
            return Ok(());
        }
        let dest = self.windows.get(&window).ok_or_else(|| bad_window(window))?;
        let origin = dest.origin;
        let mask = r.u32()?;
        let data = r.bytes(32)?.to_vec();
        if mask == 0 {
            if let Some(uid) = origin {
                self.send_event_to_client(uid, |_, _| data.clone());
            }
        } else {
            self.send_event_intersect(window, mask, |_, _| data.clone());
        }
        Ok(())
    }

    fn req_grab_pointer(&mut self, uid: u32, owner_events: u8, r: &mut Reader) -> XResult<()> {
        if self.relative_mouse {
            self.push_grab_reply(1);
            return Ok(());
        }
        let window = r.u32()?;
        if !self.windows.contains_key(&window) {
            return Err(bad_window(window));
        }
        let mask = r.u16()? as u32;
        let _ = r.skip(14);
        let status = if self.grab.window.is_some() && self.grab.client != Some(uid) {
            1
        } else if self.map_state(window) != MAP_VIEWABLE {
            3
        } else {
            self.activate_pointer_grab_with(window, owner_events == 1, mask, uid, false);
            0
        };
        self.push_grab_reply(status);
        Ok(())
    }

    fn push_grab_reply(&mut self, status: u8) {
        let mut wr = Writer::with_capacity(self.req_be, 32);
        wr.u8(1);
        wr.u8(status);
        wr.u16(0);
        wr.u32(0);
        wr.pad(24);
        self.reply(wr.into_vec());
    }

    fn req_query_pointer(&mut self, r: &mut Reader) -> XResult<()> {
        let window = r.u32()?;
        if !self.windows.contains_key(&window) {
            return Err(bad_window(window));
        }
        let (rx, ry) = self.pointer_clamped();
        let child = self.child_by_coords(window, rx, ry).unwrap_or(0);
        let (lx, ly) = self.root_point_to_local(window, rx, ry);
        let same = if self.relative_mouse { 0 } else { 1 };
        let root = self.root_id;
        let coord = self.key_but_mask();
        let mut wr = Writer::with_capacity(self.req_be, 32);
        wr.u8(1);
        wr.u8(same);
        wr.u16(0);
        wr.u32(0);
        wr.u32(root);
        wr.u32(child);
        wr.i16(rx as i16);
        wr.i16(ry as i16);
        wr.i16(lx as i16);
        wr.i16(ly as i16);
        wr.u16(coord as u16);
        wr.pad(6);
        self.reply(wr.into_vec());
        Ok(())
    }

    fn req_translate(&mut self, r: &mut Reader) -> XResult<()> {
        let src = r.u32()?;
        let dst = r.u32()?;
        let sx = r.i16()? as i32;
        let sy = r.i16()? as i32;
        if !self.windows.contains_key(&src) {
            return Err(bad_window(src));
        }
        if !self.windows.contains_key(&dst) {
            return Err(bad_window(dst));
        }
        let (rx, ry) = self.local_point_to_root(src, sx, sy);
        let (lx, ly) = self.root_point_to_local(dst, rx, ry);
        let child = self.child_by_coords(dst, rx, ry).unwrap_or(0);
        let mut wr = Writer::with_capacity(self.req_be, 32);
        wr.u8(1);
        wr.u8(1);
        wr.u16(0);
        wr.u32(0);
        wr.u32(child);
        wr.i16(lx as i16);
        wr.i16(ly as i16);
        wr.pad(16);
        self.reply(wr.into_vec());
        Ok(())
    }

    fn req_warp(&mut self, r: &mut Reader) -> XResult<()> {
        if self.relative_mouse {
            return Ok(());
        }
        let src = r.u32()?;
        let dst = r.u32()?;
        let sx = r.i16()? as i32;
        let sy = r.i16()? as i32;
        let mut sw = r.i16()? as i32;
        let mut sh = r.i16()? as i32;
        let dx = r.i16()? as i32;
        let dy = r.i16()? as i32;
        if let Some(w) = self.windows.get(&src) {
            if sw == 0 {
                sw = w.width - sx;
            }
            if sh == 0 {
                sh = w.height - sy;
            }
            let (lx, ly) = self.root_point_to_local(src, self.pointer.x, self.pointer.y);
            let inside = lx >= sx && ly >= sy && lx < sx + sw && ly < sy + sh;
            if !inside {
                return Ok(());
            }
        }
        let (nx, ny) = if dst == 0 || !self.windows.contains_key(&dst) {
            (self.pointer.x + dx, self.pointer.y + dy)
        } else {
            self.local_point_to_root(dst, dx, dy)
        };
        // Java's WarpPointer only moves the server pointer (no MotionNotify);
        // the mirror is informed through onPointer.
        self.pointer.x = nx as i16 as i32;
        self.pointer.y = ny as i16 as i32;
        self.pending.push(crate::server::Callback::Pointer { x: self.pointer.x, y: self.pointer.y });
        Ok(())
    }

    fn req_set_input_focus(&mut self, revert: u8, r: &mut Reader) -> XResult<()> {
        let window = r.u32()?;
        let _ = r.u32();
        match revert {
            0 => self.set_focus_state(None, 0),
            1 => self.set_focus_state(Some(self.root_id), 1),
            2 => {
                if !self.windows.contains_key(&window) {
                    return Err(bad_window(window));
                }
                self.set_focus_state(Some(window), 2);
            }
            _ => return Err(bad_value(revert as i32)),
        }
        Ok(())
    }

    fn req_get_input_focus(&mut self) -> XResult<()> {
        let focus = self.focus.unwrap_or(0);
        let revert = self.focus_revert;
        let mut wr = Writer::with_capacity(self.req_be, 32);
        wr.u8(1);
        wr.u8(revert);
        wr.u16(0);
        wr.u32(0);
        wr.u32(focus);
        wr.pad(20);
        self.reply(wr.into_vec());
        Ok(())
    }

    fn req_create_pixmap(&mut self, uid: u32, depth: u8, r: &mut Reader) -> XResult<()> {
        let id = r.u32()?;
        let drawable = r.u32()?;
        let width = r.u16()? as i32;
        let height = r.u16()? as i32;
        if !self.resource_ids.is_in_interval(id, self.client_base(uid)) {
            return Err(bad_id(id));
        }
        if !self.drawables.contains_key(&drawable) {
            return Err(bad_drawable(drawable));
        }
        if width <= 0 || height <= 0 {
            return Err(bad_value(width));
        }
        if depth != 1 && depth != 24 && depth != 32 {
            return Err(bad_match());
        }
        if self.contains_resource_id(id) {
            return Err(bad_id(id));
        }
        if self.create_drawable(id, width, height, depth).is_none() {
            return Err(bad_id(id));
        }
        self.pixmaps.insert(id, id);
        self.register_resource(uid, Resource::Pixmap(id));
        Ok(())
    }

    fn client_base(&self, uid: u32) -> u32 {
        self.clients.get(&uid).map(|c| c.base).unwrap_or(0)
    }

    fn req_create_gc(&mut self, uid: u32, r: &mut Reader) -> XResult<()> {
        let id = r.u32()?;
        let drawable = r.u32()?;
        let mask = r.u32()?;
        if !self.resource_ids.is_in_interval(id, self.client_base(uid)) {
            return Err(bad_id(id));
        }
        if !self.drawables.contains_key(&drawable) {
            return Err(bad_drawable(drawable));
        }
        if self.contains_resource_id(id) {
            return Err(bad_id(id));
        }
        let mut gc = Gc::new(id, drawable);
        if mask != 0 {
            gc.update(mask, r)?;
        }
        self.gcs.insert(id, gc);
        self.register_resource(uid, Resource::Gc(id));
        Ok(())
    }

    fn req_set_clip_rectangles(&mut self, ordering: u8, r: &mut Reader) -> XResult<()> {
        let gc_id = r.u32()?;
        let ox = r.i16()? as i32;
        let oy = r.i16()? as i32;
        let Some(gc) = self.gcs.get_mut(&gc_id) else { return Err(bad_gc(gc_id)) };
        let mut rects = Vec::new();
        while r.remaining() >= 8 {
            if rects.len() >= 4096 {
                break;
            }
            let x = r.i16()? as i32 + ox;
            let y = r.i16()? as i32 + oy;
            let w = r.u16()? as i32;
            let h = r.u16()? as i32;
            if w > 0 && h > 0 {
                rects.push(ClipRect { x, y, w, h });
            }
        }
        gc.set_clip(rects, ordering)
    }

    fn req_copy_area(&mut self, r: &mut Reader) -> XResult<()> {
        let src_id = r.u32()?;
        let dst_id = r.u32()?;
        let gc_id = r.u32()?;
        let sx = r.i16()? as i32;
        let sy = r.i16()? as i32;
        let dx = r.i16()? as i32;
        let dy = r.i16()? as i32;
        let w = r.i16()? as i32;
        let h = r.i16()? as i32;
        if w <= 0 || h <= 0 {
            return Ok(());
        }
        let src_depth = self
            .drawables
            .get(&src_id)
            .map(|d| d.depth)
            .ok_or_else(|| bad_drawable(src_id))?;
        let dst_depth = self
            .drawables
            .get(&dst_id)
            .map(|d| d.depth)
            .ok_or_else(|| bad_drawable(dst_id))?;
        if src_depth != dst_depth {
            return Err(bad_match());
        }
        let Some(gc) = self.gcs.get(&gc_id) else { return Err(bad_gc(gc_id)) };
        let func = gc.function;
        let clip = gc.clip().map(|s| s.to_vec());
        self.copy_between(src_id, dst_id, sx, sy, dx, dy, w, h, func, clip.as_deref());
        Ok(())
    }

    #[allow(clippy::too_many_arguments)]
    pub fn copy_between(
        &mut self,
        src_id: u32,
        dst_id: u32,
        sx: i32,
        sy: i32,
        dx: i32,
        dy: i32,
        w: i32,
        h: i32,
        func: crate::gc::Function,
        clip: Option<&[ClipRect]>,
    ) -> bool {
        if w <= 0 || h <= 0 {
            return false;
        }
        if src_id == dst_id {
            let Some(d) = self.drawables.get(&src_id) else { return false };
            let (dw, dh, depth, visual) = (d.width, d.height, d.depth, d.visual);
            let Some(buf) = d.buffer() else { return false };
            let mut tmp = match crate::drawable::Drawable::new_cpu(0, dw, dh, depth, visual) {
                Some(t) => t,
                None => return false,
            };
            if let Some(tb) = tmp.buffer_mut() {
                let n = tb.len().min(buf.len());
                tb[..n].copy_from_slice(&buf[..n]);
            }
            if let Some(dst) = self.drawables.get_mut(&dst_id) {
                dst.copy_area(&tmp, sx, sy, dx, dy, w, h, func, clip);
            }
        } else {
            let Some(src) = self.drawables.remove(&src_id) else { return false };
            if let Some(dst) = self.drawables.get_mut(&dst_id) {
                dst.copy_area(&src, sx, sy, dx, dy, w, h, func, clip);
            }
            self.drawables.insert(src_id, src);
        }
        self.touch_window(dst_id);
        true
    }

    fn req_copy_plane(&mut self, r: &mut Reader) -> XResult<()> {
        let src_id = r.u32()?;
        let dst_id = r.u32()?;
        let gc_id = r.u32()?;
        let sx = r.i16()? as i32;
        let sy = r.i16()? as i32;
        let dx = r.i16()? as i32;
        let dy = r.i16()? as i32;
        let w = r.i16()? as i32;
        let h = r.i16()? as i32;
        let _bit_plane = r.u32()?;
        if w <= 0 || h <= 0 {
            return Ok(());
        }
        let Some(src) = self.drawables.get(&src_id) else { return Err(bad_drawable(src_id)) };
        let sd = src.depth;
        let sw = src.width;
        let src_buf = if sd == 1 { src.buffer().map(|b| b.to_vec()) } else { None };
        let Some(dst) = self.drawables.get_mut(&dst_id) else { return Err(bad_drawable(dst_id)) };
        let dd = dst.depth;
        let Some(gc) = self.gcs.get(&gc_id) else { return Err(bad_gc(gc_id)) };
        let clip = gc.clip().map(|s| s.to_vec());
        let (fg, bg, func) = (gc.foreground, gc.background, gc.function);
        if let Some(buf) = src_buf {
            if dd == 24 || dd == 32 {
                let stride = sw.max(1) as usize;
                let rows = h.min(dst.height.max(0));
                let cols = w.min(dst.width.max(0));
                for row in 0..rows {
                    for col in 0..cols {
                        let sxx = sx + col;
                        let syy = sy + row;
                        if sxx < 0 || syy < 0 || sxx >= sw {
                            continue;
                        }
                        let off = syy as usize * stride + sxx as usize;
                        if off * 4 + 3 >= buf.len() {
                            continue;
                        }
                        let bit = buf[off * 4] != 0 || buf[off * 4 + 1] != 0 || buf[off * 4 + 2] != 0;
                        let color = if bit { fg } else { bg };
                        dst.fill_rect(dx + col, dy + row, 1, 1, color, clip.as_deref());
                    }
                }
                let _ = func;
                self.touch_window(dst_id);
                return Ok(());
            }
        }
        if sd != dd {
            return Err(bad_match());
        }
        self.copy_between(src_id, dst_id, sx, sy, dx, dy, w, h, func, clip.as_deref());
        Ok(())
    }

    fn req_clear_area(&mut self, r: &mut Reader) -> XResult<()> {
        let window = r.u32()?;
        let x = r.i16()? as i32;
        let y = r.i16()? as i32;
        let mut w = r.u16()? as i32;
        let mut h = r.u16()? as i32;
        let _exposures = r.u8()?;
        let _ = r.skip(3);
        let Some(win) = self.windows.get(&window) else { return Err(bad_window(window)) };
        let Some(content) = win.content else { return Ok(()) };
        if w == 0 {
            w = win.width - x;
        }
        if h == 0 {
            h = win.height - y;
        }
        let bg = win.attributes.background_pixel;
        if let Some(d) = self.drawables.get_mut(&content) {
            d.fill_rect(x, y, w, h, bg, None);
        }
        self.touch_window(content);
        Ok(())
    }

    fn req_poly_line(&mut self, mode: u8, r: &mut Reader) -> XResult<()> {
        let drawable = r.u32()?;
        let gc_id = r.u32()?;
        if !self.drawables.contains_key(&drawable) {
            return Err(bad_drawable(drawable));
        }
        let Some(gc) = self.gcs.get(&gc_id) else { return Err(bad_gc(gc_id)) };
        let (fg, lw, clip) = (gc.foreground, gc.line_width, gc.clip().map(|s| s.to_vec()));
        let mut points = Vec::new();
        while r.remaining() >= 4 {
            if points.len() >= 8192 {
                break;
            }
            let x = r.i16()? as i32;
            let y = r.i16()? as i32;
            points.push((x, y));
        }
        if mode == 0 && lw > 0 {
            if let Some(d) = self.drawables.get_mut(&drawable) {
                d.draw_lines(&points, fg, lw, clip.as_deref());
            }
            self.touch_window(drawable);
        }
        Ok(())
    }

    fn req_poly_segment(&mut self, r: &mut Reader) -> XResult<()> {
        let drawable = r.u32()?;
        let gc_id = r.u32()?;
        if !self.drawables.contains_key(&drawable) {
            return Err(bad_drawable(drawable));
        }
        let Some(gc) = self.gcs.get(&gc_id) else { return Err(bad_gc(gc_id)) };
        let (fg, lw, clip) = (gc.foreground, gc.line_width, gc.clip().map(|s| s.to_vec()));
        let mut segs = Vec::new();
        while r.remaining() >= 8 {
            let x1 = r.i16()? as i32;
            let y1 = r.i16()? as i32;
            let x2 = r.i16()? as i32;
            let y2 = r.i16()? as i32;
            segs.push((x1, y1, x2, y2));
        }
        if lw > 0 {
            if let Some(d) = self.drawables.get_mut(&drawable) {
                for (x1, y1, x2, y2) in segs {
                    d.draw_line(x1, y1, x2, y2, fg, lw, clip.as_deref());
                }
            }
            self.touch_window(drawable);
        }
        Ok(())
    }

    fn req_poly_rectangle(&mut self, r: &mut Reader) -> XResult<()> {
        let drawable = r.u32()?;
        let gc_id = r.u32()?;
        if !self.drawables.contains_key(&drawable) {
            return Err(bad_drawable(drawable));
        }
        let Some(gc) = self.gcs.get(&gc_id) else { return Err(bad_gc(gc_id)) };
        let (fg, lw, clip) = (gc.foreground, gc.line_width.max(1), gc.clip().map(|s| s.to_vec()));
        let mut rects = Vec::new();
        while r.remaining() >= 8 {
            let x = r.i16()? as i32;
            let y = r.i16()? as i32;
            let w = r.u16()? as i32;
            let h = r.u16()? as i32;
            rects.push((x, y, w, h));
        }
        if let Some(d) = self.drawables.get_mut(&drawable) {
            for (x, y, w, h) in rects {
                if w <= 0 || h <= 0 {
                    continue;
                }
                let t = lw.min(w).min(h);
                d.fill_rect(x, y, w, t, fg, clip.as_deref());
                d.fill_rect(x, y + h - t, w, t, fg, clip.as_deref());
                d.fill_rect(x, y, t, h, fg, clip.as_deref());
                d.fill_rect(x + w - t, y, t, h, fg, clip.as_deref());
            }
        }
        self.touch_window(drawable);
        Ok(())
    }

    fn req_poly_fill_rectangle(&mut self, r: &mut Reader) -> XResult<()> {
        let drawable = r.u32()?;
        let gc_id = r.u32()?;
        if !self.drawables.contains_key(&drawable) {
            return Err(bad_drawable(drawable));
        }
        let Some(gc) = self.gcs.get(&gc_id) else { return Err(bad_gc(gc_id)) };
        let bg = gc.background;
        let clip = gc.clip().map(|s| s.to_vec());
        let mut rects = Vec::new();
        while r.remaining() >= 8 {
            let x = r.i16()? as i32;
            let y = r.i16()? as i32;
            let w = r.u16()? as i32;
            let h = r.u16()? as i32;
            rects.push((x, y, w, h));
        }
        if let Some(d) = self.drawables.get_mut(&drawable) {
            for (x, y, w, h) in rects {
                d.fill_rect(x, y, w, h, bg, clip.as_deref());
            }
        }
        self.touch_window(drawable);
        Ok(())
    }

    fn req_put_image(&mut self, format: u8, r: &mut Reader) -> XResult<()> {
        let drawable = r.u32()?;
        let gc_id = r.u32()?;
        let width = r.i16()? as i32;
        let height = r.i16()? as i32;
        let dx = r.i16()? as i32;
        let dy = r.i16()? as i32;
        let left_pad = r.u8()?;
        let depth = r.u8()?;
        let _ = r.skip(2);
        let rest = r.bytes(r.remaining())?;
        let Some(d) = self.drawables.get(&drawable) else { return Err(bad_drawable(drawable)) };
        let dst_depth = d.depth;
        if !self.gcs.contains_key(&gc_id) {
            return Err(bad_gc(gc_id));
        }
        if width <= 0 || height <= 0 {
            return Err(bad_value(width));
        }
        match format {
            0 => {
                if left_pad != 0 || depth != 1 {
                    return Err(bad_match());
                }
                let stride = (((width + 31) >> 5) << 2) as usize;
                let need = stride.saturating_mul(height as usize);
                if rest.len() < need {
                    return Err(crate::proto::bad_length());
                }
                let clip = self.gcs.get(&gc_id).and_then(|g| g.clip()).map(|s| s.to_vec());
                if let Some(d) = self.drawables.get_mut(&drawable) {
                    d.draw_image(&rest, width, 0, 0, dx, dy, width, height, 1, clip.as_deref());
                }
            }
            1 => {
                if dst_depth != depth {
                    return Err(bad_match());
                }
            }
            2 => {
                if left_pad != 0 {
                    return Err(bad_match());
                }
                if depth != 1 && depth != 24 && depth != 32 {
                    return Err(bad_match());
                }
                let stride_px = width;
                let need = if depth == 1 {
                    ((((width + 31) >> 5) << 2) as usize).saturating_mul(height as usize)
                } else {
                    (stride_px as usize)
                        .saturating_mul(height as usize)
                        .saturating_mul(4)
                };
                if rest.len() < need {
                    return Err(crate::proto::bad_length());
                }
                let clip = self.gcs.get(&gc_id).and_then(|g| g.clip()).map(|s| s.to_vec());
                if let Some(d) = self.drawables.get_mut(&drawable) {
                    d.draw_image(&rest, stride_px, 0, 0, dx, dy, width, height, depth, clip.as_deref());
                }
            }
            _ => return Err(bad_value(format as i32)),
        }
        self.touch_window(drawable);
        Ok(())
    }

    fn req_get_image(&mut self, format: u8, r: &mut Reader) -> XResult<()> {
        let drawable = r.u32()?;
        let x = r.i16()? as i32;
        let y = r.i16()? as i32;
        let width = r.i16()? as i32;
        let height = r.i16()? as i32;
        let _ = r.skip(4);
        if format != 2 {
            return Err(bad_implementation());
        }
        let Some(d) = self.drawables.get(&drawable) else { return Err(bad_drawable(drawable)) };
        let (depth, visual) = (d.depth, d.visual);
        let visual_id = if self.pixmaps.contains_key(&drawable) { 0 } else { visual };
        let data = d.get_image(x, y, width, height);
        let len = data.len();
        let mut wr = Writer::with_capacity(self.req_be, 32 + len + 4);
        wr.u8(1);
        wr.u8(depth);
        wr.u16(0);
        wr.u32(((len + 3) / 4) as u32);
        wr.u32(visual_id);
        wr.pad(20);
        wr.bytes(&data);
        wr.pad((4 - (len & 3)) & 3);
        self.reply(wr.into_vec());
        Ok(())
    }

    fn req_create_cursor(&mut self, uid: u32, r: &mut Reader) -> XResult<()> {
        let id = r.u32()?;
        let source = r.u32()?;
        let mask = r.u32()?;
        if !self.resource_ids.is_in_interval(id, self.client_base(uid)) || self.contains_resource_id(id) {
            return Err(bad_id(id));
        }
        let Some(src) = self.pixmaps.get(&source).copied() else { return Err(bad_pixmap(source)) };
        if !self.drawables.contains_key(&src) {
            return Err(bad_pixmap(source));
        }
        if mask != 0 {
            let Some(md_id) = self.pixmaps.get(&mask).copied() else { return Err(bad_pixmap(mask)) };
            let Some(md) = self.drawables.get(&md_id) else { return Err(bad_pixmap(mask)) };
            let Some(sd) = self.drawables.get(&src) else { return Err(bad_pixmap(source)) };
            if md.depth != 1 || md.width != sd.width || md.height != sd.height {
                return Err(bad_match());
            }
        }
        let fore_r = (r.i16()? as u16 & 0xff) as u8;
        let fore_g = (r.i16()? as u16 & 0xff) as u8;
        let fore_b = (r.i16()? as u16 & 0xff) as u8;
        let back_r = (r.i16()? as u16 & 0xff) as u8;
        let back_g = (r.i16()? as u16 & 0xff) as u8;
        let back_b = (r.i16()? as u16 & 0xff) as u8;
        let hot_x = r.i16()? as i32;
        let hot_y = r.i16()? as i32;
        self.cursors.insert(id, Cursor {
            id,
            hot_x,
            hot_y,
            image: id,
            visible: true,
        });
        self.set_cursor_image(
            id,
            src,
            if mask != 0 { Some(mask) } else { None },
            (fore_r, fore_g, fore_b),
            (back_r, back_g, back_b),
        );
        self.register_resource(uid, Resource::Cursor(id));
        Ok(())
    }

    fn req_query_extension(&mut self, r: &mut Reader) -> XResult<()> {
        let len = r.u16()? as usize;
        let _ = r.u16()?;
        let raw = r.bytes(len)?;
        let pad = (4 - (len & 3)) & 3;
        let _ = r.skip(pad);
        let name = crate::proto::latin1_string(raw);
        let ext = match name.as_str() {
            "BIG-REQUESTS" => Some((156u8, 0u8, 0u8)),
            "MIT-SHM" => Some((155, 64, 128)),
            "DRI3" => Some((154, 0, 0)),
            "Present" => Some((153, 0, 0)),
            "SYNC" => Some((152, 0, 128)),
            _ => None,
        };
        let mut wr = Writer::with_capacity(self.req_be, 32);
        wr.u8(1);
        wr.u8(0);
        wr.u16(0);
        wr.u32(0);
        match ext {
            Some((major, first_event, first_error)) => {
                wr.u8(1);
                wr.u8(major);
                wr.u8(first_event);
                wr.u8(first_error);
                wr.pad(20);
            }
            None => {
                wr.u8(0);
                wr.pad(23);
            }
        }
        self.reply(wr.into_vec());
        Ok(())
    }

    fn req_get_keyboard_mapping(&mut self, r: &mut Reader) -> XResult<()> {
        let first = r.u8()?;
        let count = r.u8()? as usize;
        let _ = r.skip(2);
        let per = input::KEYSYMS_PER_KEYCODE as usize;
        let mut wr = Writer::with_capacity(self.req_be, 32 + count * per * 4);
        wr.u8(1);
        wr.u8(input::KEYSYMS_PER_KEYCODE);
        wr.u16(0);
        wr.u32((count * per) as u32);
        wr.pad(24);
        for i in 0..count {
            let kc = first as i32 + i as i32 - input::MIN_KEYCODE as i32;
            for sym in 0..per {
                let keysym = if kc >= 0 && (kc as usize) < input::KEYS_COUNT {
                    self.keyboard.keysyms[(kc as usize) * per + sym]
                } else {
                    0
                };
                wr.u32(keysym);
            }
        }
        self.reply(wr.into_vec());
        Ok(())
    }

    fn req_get_screen_saver(&mut self) -> XResult<()> {
        let mut wr = Writer::with_capacity(self.req_be, 32);
        wr.u8(1);
        wr.u8(0);
        wr.u16(0);
        wr.u32(0);
        wr.u16(600);
        wr.u16(600);
        wr.u8(1);
        wr.u8(1);
        wr.pad(18);
        self.reply(wr.into_vec());
        Ok(())
    }

    fn req_get_pointer_mapping(&mut self) -> XResult<()> {
        let mut wr = Writer::with_capacity(self.req_be, 36);
        wr.u8(1);
        wr.u8(3);
        wr.u16(0);
        wr.u32(1);
        wr.pad(24);
        wr.u8(1);
        wr.u8(2);
        wr.u8(3);
        wr.u8(0);
        self.reply(wr.into_vec());
        Ok(())
    }

    fn req_get_modifier_mapping(&mut self) -> XResult<()> {
        let mut wr = Writer::with_capacity(self.req_be, 40);
        wr.u8(1);
        wr.u8(1);
        wr.u16(0);
        wr.u32(2);
        wr.pad(24);
        wr.pad(8);
        self.reply(wr.into_vec());
        Ok(())
    }
}