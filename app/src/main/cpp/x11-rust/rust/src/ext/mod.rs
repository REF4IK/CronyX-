//! X11 extensions: BigReq, MIT-SHM, DRI3, Present, Sync.

pub mod bigreq;
pub mod dri3;
pub mod mitshm;
pub mod present;
pub mod sync;

use std::sync::Arc;

use crate::conn::ClientInfo;
use crate::proto::{bad_implementation, Reader, XResult};
use crate::server::State;

pub fn dispatch(
    st: &mut State,
    client: &Arc<ClientInfo>,
    opcode: u8,
    data: u8,
    r: &mut Reader,
    _be: bool,
) -> XResult<()> {
    match opcode {
        156 => bigreq::handle(st, data, r),
        155 => mitshm::handle(st, client, data, r),
        154 => dri3::handle(st, client, data, r),
        153 => present::handle(st, client, data, r),
        152 => sync::handle(st, client, data, r),
        _ => Err(bad_implementation()),
    }
}