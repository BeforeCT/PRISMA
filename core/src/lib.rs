//! Prisma native core: per-profile local proxy forwarders.

pub mod net;
pub mod parse;

use parse::{Kind, Upstream};
use std::collections::HashMap;
use std::sync::{Mutex, OnceLock};
use std::time::{Duration, Instant};
use tokio::runtime::Runtime;
use tokio::task::JoinHandle;

/// The shared runtime. Starting it can fail (no threads or file descriptors
/// left); that is an error for the caller to show, never a reason to end the app.
fn runtime() -> Result<&'static Runtime, String> {
    static RT: OnceLock<Result<Runtime, String>> = OnceLock::new();
    RT.get_or_init(|| {
        tokio::runtime::Builder::new_multi_thread()
            .worker_threads(2)
            .thread_stack_size(256 * 1024)
            .enable_io()
            .enable_time()
            .build()
            .map_err(|e| format!("cannot start the proxy core: {e}"))
    })
    .as_ref()
    .map_err(|e| e.clone())
}

fn servers() -> std::sync::MutexGuard<'static, HashMap<u16, JoinHandle<()>>> {
    static S: OnceLock<Mutex<HashMap<u16, JoinHandle<()>>>> = OnceLock::new();
    // A poisoned lock still guards a usable map.
    S.get_or_init(|| Mutex::new(HashMap::new())).lock().unwrap_or_else(|e| e.into_inner())
}

/// Starts a forwarder on `127.0.0.1:<random port>` for the given proxy string
/// and returns the port.
pub fn start(proxy: &str) -> Result<u16, String> {
    start_on(proxy, "127.0.0.1")
}

/// Starts a forwarder on `<host>:<random port>`. `host` must be an address of this
/// device itself (127.x.y.z). The app picks one at random for each run: any app on
/// the phone can connect to a loopback port, and one that found the forwarder could
/// send its own traffic through the user's proxy. An address to be guessed among
/// sixteen million, on top of the port, puts finding it by scanning out of reach.
pub fn start_on(proxy: &str, host: &str) -> Result<u16, String> {
    let upstream = parse::parse(proxy)?.upstream;
    let addr: std::net::Ipv4Addr = host.parse().map_err(|_| "bad local address".to_string())?;
    if !addr.is_loopback() {
        return Err("the forwarder only listens on this device".to_string());
    }
    let rt = runtime()?;
    let listener = rt
        .block_on(tokio::net::TcpListener::bind((addr, 0)))
        .map_err(|e| e.to_string())?;
    let port = listener.local_addr().map_err(|e| e.to_string())?.port();
    let handle = rt.spawn(net::serve(listener, upstream));
    servers().insert(port, handle);
    Ok(port)
}

/// Stops a forwarder and drops all of its open tunnels.
pub fn stop(port: u16) {
    let handle = servers().remove(&port);
    if let (Some(h), Ok(rt)) = (handle, runtime()) {
        h.abort();
        // Wait until the listener and its tunnels are really gone.
        let _ = rt.block_on(h);
    }
}

/// Tests a proxy. Without an explicit scheme the type is detected by trying
/// HTTP, SOCKS5 and SOCKS4 in turn. Returns `(millis, canonical, ip-json)`.
pub fn check(proxy: &str, timeout: Duration) -> Result<(u128, String, String), String> {
    let parsed = parse::parse(proxy)?;
    let Some(base) = parsed.upstream else {
        let t = Instant::now();
        let body = runtime()?.block_on(net::probe(None, timeout)).map_err(|e| e.to_string())?;
        return Ok((t.elapsed().as_millis(), String::new(), body));
    };
    let kinds: &[Kind] = if parsed.explicit_scheme { &[base.kind] } else { &[Kind::Http, Kind::Socks5, Kind::Socks4, Kind::Https] };
    let mut last = String::new();
    for &kind in kinds {
        let candidate = Upstream { kind, ..base.clone() };
        let t = Instant::now();
        match runtime()?.block_on(net::probe(Some(&candidate), timeout)) {
            Ok(body) => return Ok((t.elapsed().as_millis(), parse::canonical(&candidate), body)),
            Err(e) => last = format!("{}: {e}", kind.scheme()),
        }
    }
    Err(last)
}

mod jni_api {
    use jni::objects::{JClass, JString};
    use jni::sys::{jint, jstring};
    use jni::JNIEnv;
    use std::time::Duration;

    /// The Java string, or `None` when it cannot be read (for example text
    /// with a broken surrogate pair). An unreadable proxy must not be mistaken
    /// for an empty one, which would mean "no proxy".
    fn arg(env: &mut JNIEnv, s: &JString) -> Option<String> {
        env.get_string(s).ok().map(|v| v.into())
    }

    const UNREADABLE: &str = "teks proxy tidak terbaca";

    fn ret(env: &mut JNIEnv, s: String) -> jstring {
        env.new_string(s).map(|v| v.into_raw()).unwrap_or(std::ptr::null_mut())
    }

    /// Returns the local port, or -1 when the proxy string is invalid.
    #[no_mangle]
    pub extern "system" fn Java_app_lite_container_Core_start<'l>(mut env: JNIEnv<'l>, _c: JClass<'l>, proxy: JString<'l>) -> jint {
        let Some(p) = arg(&mut env, &proxy) else { return -1 };
        crate::start(&p).map(|v| v as jint).unwrap_or(-1)
    }

    /// Returns the local port on loopback address `host`, or -1.
    #[no_mangle]
    pub extern "system" fn Java_app_lite_container_Core_startOn<'l>(mut env: JNIEnv<'l>, _c: JClass<'l>, proxy: JString<'l>, host: JString<'l>) -> jint {
        let Some(p) = arg(&mut env, &proxy) else { return -1 };
        let Some(h) = arg(&mut env, &host) else { return -1 };
        crate::start_on(&p, &h).map(|v| v as jint).unwrap_or(-1)
    }

    #[no_mangle]
    pub extern "system" fn Java_app_lite_container_Core_stop<'l>(_env: JNIEnv<'l>, _c: JClass<'l>, port: jint) {
        if (1..=65535).contains(&port) {
            crate::stop(port as u16);
        }
    }

    /// Returns the canonical proxy URL, `""` for direct, or `ERR <message>`.
    #[no_mangle]
    pub extern "system" fn Java_app_lite_container_Core_normalize<'l>(mut env: JNIEnv<'l>, _c: JClass<'l>, proxy: JString<'l>) -> jstring {
        let Some(p) = arg(&mut env, &proxy) else { return ret(&mut env, format!("ERR {UNREADABLE}")) };
        let out = match crate::parse::parse(&p) {
            Ok(parsed) => parsed.upstream.map(|u| crate::parse::canonical(&u)).unwrap_or_default(),
            Err(e) => format!("ERR {e}"),
        };
        ret(&mut env, out)
    }

    /// Returns `OK\n<ms>\n<canonical>\n<json>` or `ERR\n<message>`.
    #[no_mangle]
    pub extern "system" fn Java_app_lite_container_Core_check<'l>(mut env: JNIEnv<'l>, _c: JClass<'l>, proxy: JString<'l>, timeout_ms: jint) -> jstring {
        let Some(p) = arg(&mut env, &proxy) else { return ret(&mut env, format!("ERR\n{UNREADABLE}")) };
        let out = match crate::check(&p, Duration::from_millis(timeout_ms.max(1000) as u64)) {
            Ok((ms, canonical, body)) => format!("OK\n{ms}\n{canonical}\n{body}"),
            Err(e) => format!("ERR\n{e}"),
        };
        ret(&mut env, out)
    }
}
