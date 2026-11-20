//! SYNC fences (port of `extensions/SyncExtension.java`).

use std::sync::Arc;

use crate::conn::ClientInfo;
use crate::proto::{Reader, XResult};
use crate::server::State;

pub fn handle(
    st: &mut State,
    client: &Arc<ClientInfo>,
    opcode: u8,
    r: &mut Reader,
) -> XResult<()> {
    match opcode {
        14 => {
            let _ = r.u32()?;
            let id = r.u32()?;
            if st.fences.contains_key(&id) {
                return Err(crate::proto::bad_id(id));
            }
            let initially = r.u8()? == 1;
            let _ = r.skip(3);
            st.fences.insert(id, initially);
            st.fence_owner.insert(id, client.uid);
            Ok(())
        }
        15 => {
            let id = r.u32()?;
            if !st.fences.contains_key(&id) {
                return Err(crate::proto::XError::new(crate::proto::BAD_FENCE, id));
            }
            st.fences.insert(id, true);
            crate::server::wake_pacer();
            Ok(())
        }
        16 => {
            let id = r.u32()?;
            match st.fences.get(&id).copied() {
                None => Err(crate::proto::XError::new(crate::proto::BAD_FENCE, id)),
                Some(false) => Err(crate::proto::bad_match()),
                Some(true) => {
                    st.fences.insert(id, false);
                    Ok(())
                }
            }
        }
        17 => {
            let id = r.u32()?;
            if st.fences.remove(&id).is_none() {
                return Err(crate::proto::XError::new(crate::proto::BAD_FENCE, id));
            }
            st.fence_owner.remove(&id);
            Ok(())
        }
        19 => Ok(()), // handled without the state lock in Inner::handle_request
        _ => Err(crate::proto::bad_implementation()),
    }
}