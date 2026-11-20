//! JNI faР В РІР‚СљР вЂ™Р’В§ade: exact symbols of `com.winlator.cmod.xserver.rust.RustXServer`.

use std::sync::atomic::Ordering;
use std::sync::Arc;
use std::time::Duration;

use jni::objects::{GlobalRef, JByteBuffer, JMethodID, JObject, JString, JValue};
use jni::signature::{Primitive, ReturnType};
use jni::sys::{jboolean, jclass, jint, jlong, jobject, JNI_FALSE, JNI_TRUE};
use jni::{JNIEnv, JavaVM};

use crate::conn;
use crate::ext::present;
use crate::server::{now_ns, Callback, Inner, ServerHandle, State, Threads};

pub struct Bridge {
    vm: JavaVM,
    listener: GlobalRef,
    on_window_created: JMethodID,
    on_window_destroyed: JMethodID,
    on_window_mapped: JMethodID,
    on_window_unmapped: JMethodID,
    on_window_geometry: JMethodID,
    on_window_buffer: JMethodID,
    on_window_content: JMethodID,
    on_window_metadata: JMethodID,
    on_window_present: JMethodID,
    on_window_cpu: JMethodID,
    on_cursor_changed: JMethodID,
    on_pointer: JMethodID,
    on_focus: JMethodID,
    get_shm_fd: JMethodID,
}

unsafe impl Send for Bridge {}
unsafe impl Sync for Bridge {}

fn call_void(
    env: &mut JNIEnv,
    obj: &JObject,
    id: JMethodID,
    args: &[JValue],
) -> jni::errors::Result<()> {
    let raw: Vec<jni::sys::jvalue> = args.iter().map(|v| v.as_jni()).collect();
    unsafe {
        env.call_method_unchecked(
            obj,
            id,
            ReturnType::Primitive(Primitive::Void),
            &raw,
        )?;
    }
    Ok(())
}

impl Bridge {
    fn new(env: &mut JNIEnv, listener: &JObject) -> Option<Arc<Bridge>> {
        if listener.is_null() {
            return None;
        }
        let class = env.get_object_class(listener).ok()?;
        let method = |env: &mut JNIEnv, name: &str, sig: &str| -> Option<JMethodID> {
            env.get_method_id(&class, name, sig).ok()
        };
        let bridge = Bridge {
            vm: env.get_java_vm().ok()?,
            listener: env.new_global_ref(listener).ok()?,
            on_window_created: method(env, "onWindowCreated", "(IIIIIIIZZ)V")?,
            on_window_destroyed: method(env, "onWindowDestroyed", "(I)V")?,
            on_window_mapped: method(env, "onWindowMapped", "(I)V")?,
            on_window_unmapped: method(env, "onWindowUnmapped", "(I)V")?,
            on_window_geometry: method(env, "onWindowGeometry", "(IIIII)V")?,
            on_window_buffer: method(env, "onWindowBuffer", "(III)V")?,
            on_window_content: method(env, "onWindowContent", "(I)V")?,
            on_window_metadata: method(
                env,
                "onWindowMetadata",
                "(ILjava/lang/String;Ljava/lang/String;IJI)V",
            )?,
            on_window_present: method(env, "onWindowPresent", "(IIIIIII)V")?,
            on_window_cpu: method(env, "onWindowCpu", "(I)V")?,
            on_cursor_changed: method(env, "onCursorChanged", "(IIIIIIZ)V")?,
            on_pointer: method(env, "onPointer", "(II)V")?,
            on_focus: method(env, "onFocus", "(I)V")?,
            get_shm_fd: method(env, "getShmFd", "(I)I")?,
        };
        Some(Arc::new(bridge))
    }

    pub fn get_shm_fd(&self, shmid: i32) -> i32 {
        let mut env = match self.vm.attach_current_thread() {
            Ok(e) => e,
            Err(_) => return -1,
        };
        let args = [JValue::Int(shmid)];
        let raw: Vec<jni::sys::jvalue> = args.iter().map(|v| v.as_jni()).collect();
        let result = unsafe {
            env.call_method_unchecked(
                self.listener.as_obj(),
                self.get_shm_fd,
                ReturnType::Primitive(Primitive::Int),
                &raw,
            )
        };
        if let Ok(true) = env.exception_check() {
            let _ = env.exception_clear();
        }
        match result {
            Ok(v) => v.i().unwrap_or(-1),
            Err(_) => -1,
        }
    }

    pub fn invoke(&self, cb: Callback) {
        let mut env = match self.vm.attach_current_thread() {
            Ok(e) => e,
            Err(_) => {
                if let Callback::WindowPresent { fd, .. } = cb {
                    if fd >= 0 {
                        unsafe { libc::close(fd) };
                    }
                }
                return;
            }
        };
        let obj = self.listener.as_obj();
        let r = {
            match cb {
                Callback::WindowCreated {
                    id,
                    parent,
                    x,
                    y,
                    width,
                    height,
                    depth,
                    input_output,
                    override_redirect,
                } => {
                    let args = [
                        JValue::Int(id as i32),
                        JValue::Int(parent),
                        JValue::Int(x),
                        JValue::Int(y),
                        JValue::Int(width),
                        JValue::Int(height),
                        JValue::Int(depth),
                        JValue::Bool(if input_output { 1 } else { 0 }),
                        JValue::Bool(if override_redirect { 1 } else { 0 }),
                    ];
                    call_void(&mut env, obj, self.on_window_created, &args)
                }
                Callback::WindowDestroyed(id) => {
                    let args = [JValue::Int(id as i32)];
                    call_void(&mut env, obj, self.on_window_destroyed, &args)
                }
                Callback::WindowMapped(id) => {
                    let args = [JValue::Int(id as i32)];
                    call_void(&mut env, obj, self.on_window_mapped, &args)
                }
                Callback::WindowUnmapped(id) => {
                    let args = [JValue::Int(id as i32)];
                    call_void(&mut env, obj, self.on_window_unmapped, &args)
                }
                Callback::WindowGeometry {
                    id,
                    x,
                    y,
                    width,
                    height,
                } => {
                    let args = [
                        JValue::Int(id as i32),
                        JValue::Int(x),
                        JValue::Int(y),
                        JValue::Int(width),
                        JValue::Int(height),
                    ];
                    call_void(&mut env, obj, self.on_window_geometry, &args)
                }
                Callback::WindowBuffer { id, width, height } => {
                    let args = [
                        JValue::Int(id as i32),
                        JValue::Int(width),
                        JValue::Int(height),
                    ];
                    call_void(&mut env, obj, self.on_window_buffer, &args)
                }
                Callback::WindowContent(id) => {
                    let args = [JValue::Int(id as i32)];
                    call_void(&mut env, obj, self.on_window_content, &args)
                }
                Callback::WindowMetadata {
                    id,
                    name,
                    class,
                    pid,
                    hwnd,
                    group,
                } => {
                    let jname = env.new_string(&name).ok();
                    let jclass = env.new_string(&class).ok();
                    let null = JObject::null();
                    let name_obj = jname.as_ref().map(|s| &**s).unwrap_or(&null);
                    let class_obj = jclass.as_ref().map(|s| &**s).unwrap_or(&null);
                    let args = [
                        JValue::Int(id as i32),
                        JValue::Object(name_obj),
                        JValue::Object(class_obj),
                        JValue::Int(pid),
                        JValue::Long(hwnd),
                        JValue::Int(group),
                    ];
                    call_void(&mut env, obj, self.on_window_metadata, &args)
                }
                Callback::WindowPresent {
                    id,
                    pixmap,
                    fd,
                    peer: _,
                    width,
                    height,
                    x_off,
                    y_off,
                } => {
                    let args = [
                        JValue::Int(id as i32),
                        JValue::Int(pixmap as i32),
                        JValue::Int(fd),
                        JValue::Int(width),
                        JValue::Int(height),
                        JValue::Int(x_off),
                        JValue::Int(y_off),
                    ];
                    call_void(&mut env, obj, self.on_window_present, &args)
                }
                Callback::WindowCpu(id) => {
                    let args = [JValue::Int(id as i32)];
                    call_void(&mut env, obj, self.on_window_cpu, &args)
                }
                Callback::CursorChanged {
                    window,
                    cursor,
                    hot_x,
                    hot_y,
                    width,
                    height,
                    visible,
                } => {
                    let args = [
                        JValue::Int(window as i32),
                        JValue::Int(cursor as i32),
                        JValue::Int(hot_x),
                        JValue::Int(hot_y),
                        JValue::Int(width),
                        JValue::Int(height),
                        JValue::Bool(if visible { 1 } else { 0 }),
                    ];
                    call_void(&mut env, obj, self.on_cursor_changed, &args)
                }
                Callback::Pointer { x, y } => {
                    let args = [JValue::Int(x), JValue::Int(y)];
                    call_void(&mut env, obj, self.on_pointer, &args)
                }
                Callback::Focus(id) => {
                    let args = [JValue::Int(id as i32)];
                    call_void(&mut env, obj, self.on_focus, &args)
                }
            }
        };
        let had_exception = env.exception_check().unwrap_or(false);
        if had_exception {
            let _ = env.exception_clear();
            if let Err(_) = r {
                // Nothing else we can do; the mirror layer must not throw.
            }
        }
    }
}

fn inner_from_handle(handle: jlong) -> Option<Arc<Inner>> {
    if handle == 0 {
        return None;
    }
    let ptr = handle as *const ServerHandle;
    unsafe { ptr.as_ref().map(|h| h.inner.clone()) }
}

#[no_mangle]
pub extern "system" fn Java_com_winlator_cmod_xserver_rust_RustXServer_nativeCreate(
    _env: JNIEnv,
    _class: jclass,
    width: jint,
    height: jint,
    depth: jint,
) -> jlong {
    let Some(state) = State::new(width, height, depth) else {
        return 0;
    };
    let inner = Arc::new(Inner::new(state));
    let handle = Box::new(ServerHandle { inner });
    Box::into_raw(handle) as jlong
}

#[no_mangle]
pub extern "system" fn Java_com_winlator_cmod_xserver_rust_RustXServer_nativeStart(
    mut env: JNIEnv,
    _class: jclass,
    handle: jlong,
    socket_path: JString,
    listener: JObject,
) -> jboolean {
    let Some(inner) = inner_from_handle(handle) else {
        return JNI_FALSE;
    };
    if inner.running.load(Ordering::SeqCst) {
        return JNI_FALSE;
    }
    let path: String = match env.get_string(&socket_path) {
        Ok(s) => s.into(),
        Err(_) => return JNI_FALSE,
    };
    crate::log::info(&format!("starting server at {path}"));
    let Some(bridge) = Bridge::new(&mut env, &listener) else {
        return JNI_FALSE;
    };
    { let mut b = match inner.bridge.lock() { Ok(g) => g, Err(e) => e.into_inner() }; *b = Some(bridge.clone()); }
    {
        let mut st = inner.lock_state();
        st.bridge = Some(bridge);
    }

    let listener_fd = match conn::create_listener(&path) {
        Some(fd) => fd,
        None => {
            crate::log::error("create_listener failed");
            return JNI_FALSE;
        }
    };
    let epoll_fd = unsafe { libc::epoll_create1(libc::EPOLL_CLOEXEC) };
    if epoll_fd < 0 {
        unsafe { libc::close(listener_fd) };
        return JNI_FALSE;
    }
    let stop_fd = unsafe { libc::eventfd(0, libc::EFD_NONBLOCK | libc::EFD_CLOEXEC) };
    if stop_fd < 0 {
        unsafe {
            libc::close(listener_fd);
            libc::close(epoll_fd);
        }
        return JNI_FALSE;
    }
    if !conn::epoll_add(epoll_fd, listener_fd, libc::EPOLLIN as u32)
        || !conn::epoll_add(epoll_fd, stop_fd, libc::EPOLLIN as u32)
    {
        unsafe {
            libc::close(listener_fd);
            libc::close(stop_fd);
            libc::close(epoll_fd);
        }
        return JNI_FALSE;
    }
    inner.stop_fd.store(stop_fd, Ordering::SeqCst);
    inner.running.store(true, Ordering::SeqCst);
    crate::server::set_pacer_hub(Some(inner.clone()));

    // Root window exists since nativeCreate; announce it before the epoll
    // thread can accept clients so the mirror sees the root first.
    let pending = {
        let mut st = inner.lock_state();
        st.queue_window_created(crate::server::ROOT_ID);
        st.pending.push(Callback::WindowMapped(crate::server::ROOT_ID));
        st.finish();
        std::mem::take(&mut st.pending)
    };
    inner.dispatch(pending);

    let epoll_inner = inner.clone();
    let epoll_thread = std::thread::Builder::new()
        .name("x11rust-epoll".into())
        .spawn(move || conn::run_epoll(epoll_inner, listener_fd, epoll_fd, stop_fd))
        .ok();
    let ticker_inner = inner.clone();
    let ticker_thread = std::thread::Builder::new()
        .name("x11rust-tick".into())
        .spawn(move || ticker_loop(ticker_inner))
        .ok();
    let pacer_inner = inner.clone();
    let pacer_thread = std::thread::Builder::new()
        .name("x11rust-pacer".into())
        .spawn(move || present::run_pacer(pacer_inner))
        .ok();
    {
        let mut th = match inner.threads.lock() {
            Ok(t) => t,
            Err(e) => e.into_inner(),
        };
        *th = Threads {
            epoll: epoll_thread,
            ticker: ticker_thread,
            pacer: pacer_thread,
        };
    }

    // Root window exists since nativeCreate; announced above.
    JNI_TRUE
}

#[no_mangle]
pub extern "system" fn Java_com_winlator_cmod_xserver_rust_RustXServer_nativeStop(
    _env: JNIEnv,
    _class: jclass,
    handle: jlong,
) {
    if let Some(inner) = inner_from_handle(handle) {
        stop_inner(&inner);
    }
}

#[no_mangle]
pub extern "system" fn Java_com_winlator_cmod_xserver_rust_RustXServer_nativeDestroy(
    env: JNIEnv,
    _class: jclass,
    handle: jlong,
) {
    if handle == 0 {
        return;
    }
    {
        let Some(inner) = inner_from_handle(handle) else { return };
        stop_inner(&inner);
        {
            let mut st = inner.lock_state();
            st.cleanup();
            st.bridge = None;
        }
        { let mut b = match inner.bridge.lock() { Ok(g) => g, Err(e) => e.into_inner() }; *b = None; }
    }
    let _ = env;
    unsafe {
        drop(Box::from_raw(handle as *mut ServerHandle));
    }
    crate::server::set_pacer_hub(None);
}

#[no_mangle]
pub extern "system" fn Java_com_winlator_cmod_xserver_rust_RustXServer_nativeGetBuffer(
    mut env: JNIEnv,
    _class: jclass,
    handle: jlong,
    drawable_id: jint,
) -> jobject {
    let Some(inner) = inner_from_handle(handle) else {
        return std::ptr::null_mut();
    };
    let (ptr, len) = {
        let st = inner.lock_state();
        let Some(d) = st.drawables.get(&(drawable_id as u32)) else {
            return std::ptr::null_mut();
        };
        let expect = (d.width.max(0) as usize)
            .saturating_mul(d.height.max(0) as usize)
            .saturating_mul(4);
        match &d.mem {
            crate::drawable::Mem::Cpu(v) => (v.as_ptr() as *mut u8, v.len().min(expect)),
            crate::drawable::Mem::Mapped(m) => {
                (m.as_slice().as_ptr() as *mut u8, m.as_slice().len().min(expect))
            }
            crate::drawable::Mem::Ahb(_) => return std::ptr::null_mut(),
        }
    };
    if ptr.is_null() || len == 0 {
        return std::ptr::null_mut();
    }
    unsafe {
        match env.new_direct_byte_buffer(ptr, len) {
            Ok(buf) => {
                let obj: JByteBuffer = buf;
                obj.into_raw()
            }
            Err(_) => std::ptr::null_mut(),
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_com_winlator_cmod_xserver_rust_RustXServer_nativeDrawableStride(
    _env: JNIEnv,
    _class: jclass,
    handle: jlong,
    drawable_id: jint,
) -> jint {
    let Some(inner) = inner_from_handle(handle) else { return 0 };
    let st = inner.lock_state();
    st.drawables
        .get(&(drawable_id as u32))
        .map(|d| d.stride())
        .unwrap_or(0)
}

#[no_mangle]
pub extern "system" fn Java_com_winlator_cmod_xserver_rust_RustXServer_nativeCommand(
    _env: JNIEnv,
    _class: jclass,
    handle: jlong,
    cmd: jint,
    a: jint,
    b: jint,
    c: jint,
    d: jint,
    e: jint,
) -> jlong {
    let Some(inner) = inner_from_handle(handle) else { return 0 };
    let (pending, result) = {
        let mut st = inner.lock_state();
        let r = st.command(cmd, a, b, c, d, e);
        st.finish();
        let pending = std::mem::take(&mut st.pending);
        (pending, r)
    };
    inner.dispatch(pending);
    result
}

fn stop_inner(inner: &Inner) {
    if !inner.running.swap(false, Ordering::SeqCst) {
        return;
    }
    let stop_fd = inner.stop_fd.load(Ordering::SeqCst);
    if stop_fd >= 0 {
        let one = 1u64;
        unsafe {
            libc::write(stop_fd, &one as *const u64 as *const libc::c_void, 8);
        }
    }
    inner.pacer_cv.notify_all();
    let mut th = match inner.threads.lock() {
        Ok(t) => t,
        Err(e) => e.into_inner(),
    };
    if let Some(h) = th.epoll.take() {
        let _ = h.join();
    }
    if let Some(h) = th.ticker.take() {
        let _ = h.join();
    }
    if let Some(h) = th.pacer.take() {
        let _ = h.join();
    }
    inner.stop_fd.store(-1, Ordering::SeqCst);
}

fn ticker_loop(inner: Arc<Inner>) {
    while inner.running.load(Ordering::Relaxed) {
        std::thread::sleep(Duration::from_millis(4));
        let pending = {
            let mut st = inner.lock_state();
            let ids = st.take_dirty_content(now_ns());
            st.queue_content(ids);
            st.finish();
            std::mem::take(&mut st.pending)
        };
        inner.dispatch(pending);
    }
}