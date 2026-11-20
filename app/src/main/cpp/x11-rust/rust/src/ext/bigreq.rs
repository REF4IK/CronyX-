//! BIG-REQUESTS (port of `extensions/BigReqExtension.java`).

use crate::proto::{Reader, Writer, XResult};
use crate::server::State;

pub fn handle(st: &mut State, _data: u8, _r: &mut Reader) -> XResult<()> {
    let mut w = Writer::with_capacity(st.req_be, 32);
    w.u8(1);
    w.u8(0);
    w.u16(0);
    w.u32(0);
    w.u32(4_194_303);
    w.pad(20);
    st.reply(w.into_vec());
    Ok(())
}