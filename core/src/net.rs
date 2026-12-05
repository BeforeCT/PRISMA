//! Local HTTP proxy that chains every connection through one upstream proxy
//! (HTTP, HTTPS, SOCKS4/4a, SOCKS5, with or without credentials).
//!
//! The forwarder fails closed: when the upstream is unreachable the client
//! gets a 502 and nothing is ever sent directly.

use crate::parse::{Kind, Upstream};
use std::io;
use std::net::{IpAddr, Ipv4Addr};
use std::sync::{Arc, OnceLock};
use std::time::Duration;
use tokio::io::{AsyncRead, AsyncReadExt, AsyncWrite, AsyncWriteExt};
use tokio::net::{TcpListener, TcpStream};
use tokio::task::JoinSet;
use tokio_rustls::rustls::pki_types::ServerName;
use tokio_rustls::rustls::{ClientConfig, RootCertStore};
use tokio_rustls::TlsConnector;

pub trait Io: AsyncRead + AsyncWrite + Unpin + Send {}
impl<T: AsyncRead + AsyncWrite + Unpin + Send> Io for T {}
pub type Stream = Box<dyn Io>;

const HANDSHAKE_TIMEOUT: Duration = Duration::from_secs(25);
const MAX_HEAD: usize = 64 * 1024;
/// How long a client may take to send its request head. Without a limit, sockets that
/// send nothing would each hold a file descriptor of the app for as long as they liked.
const HEAD_TIMEOUT: Duration = Duration::from_secs(30);
/// Most clients of one forwarder served at once. A browser keeps a few dozen connections
/// to its proxy; far more than that is not the browser, and is turned away.
const MAX_CLIENTS: usize = 512;

fn err<T>(msg: impl Into<String>) -> io::Result<T> {
    Err(io::Error::new(io::ErrorKind::Other, msg.into()))
}

fn b64(input: &[u8]) -> String {
    const T: &[u8; 64] = b"ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";
    let mut out = String::with_capacity(input.len().div_ceil(3) * 4);
    for c in input.chunks(3) {
        let n = (c[0] as u32) << 16 | (*c.get(1).unwrap_or(&0) as u32) << 8 | *c.get(2).unwrap_or(&0) as u32;
        out.push(T[(n >> 18) as usize & 63] as char);
        out.push(T[(n >> 12) as usize & 63] as char);
        out.push(if c.len() > 1 { T[(n >> 6) as usize & 63] as char } else { '=' });
        out.push(if c.len() > 2 { T[n as usize & 63] as char } else { '=' });
    }
    out
}

fn basic_auth(u: &Upstream) -> String {
    match &u.user {
        Some(user) => {
            let raw = format!("{}:{}", user, u.pass.as_deref().unwrap_or(""));
            format!("Proxy-Authorization: Basic {}\r\n", b64(raw.as_bytes()))
        }
        None => String::new(),
    }
}

fn authority(host: &str, port: u16) -> String {
    if host.contains(':') { format!("[{host}]:{port}") } else { format!("{host}:{port}") }
}

fn tls() -> TlsConnector {
    static CFG: OnceLock<Arc<ClientConfig>> = OnceLock::new();
    let cfg = CFG.get_or_init(|| {
        let mut roots = RootCertStore::empty();
        roots.extend(webpki_roots::TLS_SERVER_ROOTS.iter().cloned());
        Arc::new(ClientConfig::builder().with_root_certificates(roots).with_no_client_auth())
    });
    TlsConnector::from(cfg.clone())
}

/// TCP (plus TLS for `https://` proxies) connection to the proxy itself.
async fn dial_proxy(u: &Upstream) -> io::Result<Stream> {
    let tcp = TcpStream::connect((u.host.as_str(), u.port)).await?;
    tcp.set_nodelay(true).ok();
    if u.kind == Kind::Https {
        let name = ServerName::try_from(u.host.clone()).map_err(|e| io::Error::new(io::ErrorKind::InvalidInput, e))?;
        Ok(Box::new(tls().connect(name, tcp).await?))
    } else {
        Ok(Box::new(tcp))
    }
}

/// Reads an HTTP head byte by byte so nothing after the blank line is consumed.
async fn read_reply_head(s: &mut Stream) -> io::Result<Vec<u8>> {
    let mut head = Vec::with_capacity(256);
    let mut b = [0u8; 1];
    while !head.ends_with(b"\r\n\r\n") {
        if head.len() > 8192 {
            return err("proxy reply too large");
        }
        if s.read(&mut b).await? == 0 {
            return err("proxy closed the connection");
        }
        head.push(b[0]);
    }
    Ok(head)
}

async fn http_connect(u: &Upstream, host: &str, port: u16) -> io::Result<Stream> {
    let mut s = dial_proxy(u).await?;
    let target = authority(host, port);
    let req = format!("CONNECT {target} HTTP/1.1\r\nHost: {target}\r\n{}\r\n", basic_auth(u));
    s.write_all(req.as_bytes()).await?;
    let head = read_reply_head(&mut s).await?;
    let line = String::from_utf8_lossy(head.split(|c| *c == b'\r').next().unwrap_or(&[])).into_owned();
    match line.split_whitespace().nth(1) {
        Some("200") => Ok(s),
        Some("407") => err("proxy authentication failed (407)"),
        _ => err(format!("proxy refused CONNECT: {line}")),
    }
}

async fn socks5(u: &Upstream, host: &str, port: u16) -> io::Result<Stream> {
    let mut s = dial_proxy(u).await?;
    let with_auth = u.user.is_some();
    s.write_all(if with_auth { &[5, 2, 0, 2] } else { &[5, 1, 0] }).await?;
    let mut r = [0u8; 2];
    s.read_exact(&mut r).await?;
    if r[0] != 5 {
        return err("not a SOCKS5 proxy");
    }
    match r[1] {
        0 => {}
        2 if with_auth => {
            let user = u.user.as_deref().unwrap_or("").as_bytes();
            let pass = u.pass.as_deref().unwrap_or("").as_bytes();
            if user.len() > 255 || pass.len() > 255 {
                return err("SOCKS5 credentials too long");
            }
            let mut m = vec![1, user.len() as u8];
            m.extend_from_slice(user);
            m.push(pass.len() as u8);
            m.extend_from_slice(pass);
            s.write_all(&m).await?;
            s.read_exact(&mut r).await?;
            if r[1] != 0 {
                return err("SOCKS5 authentication failed");
            }
        }
        _ => return err("SOCKS5 proxy requires credentials"),
    }
    let mut m = vec![5, 1, 0];
    match host.parse::<IpAddr>() {
        Ok(IpAddr::V4(ip)) => {
            m.push(1);
            m.extend_from_slice(&ip.octets());
        }
        Ok(IpAddr::V6(ip)) => {
            m.push(4);
            m.extend_from_slice(&ip.octets());
        }
        Err(_) => {
            if host.len() > 255 {
                return err("hostname too long");
            }
            m.push(3);
            m.push(host.len() as u8);
            m.extend_from_slice(host.as_bytes());
        }
    }
    m.extend_from_slice(&port.to_be_bytes());
    s.write_all(&m).await?;
    let mut h = [0u8; 4];
    s.read_exact(&mut h).await?;
    if h[1] != 0 {
        return err(format!("SOCKS5 connect failed (code {})", h[1]));
    }
    let skip = match h[3] {
        1 => 4,
        4 => 16,
        3 => {
            let mut l = [0u8; 1];
            s.read_exact(&mut l).await?;
            l[0] as usize
        }
        _ => return err("bad SOCKS5 reply"),
    };
    let mut rest = vec![0u8; skip + 2];
    s.read_exact(&mut rest).await?;
    Ok(s)
}

async fn socks4(u: &Upstream, host: &str, port: u16) -> io::Result<Stream> {
    let mut s = dial_proxy(u).await?;
    let mut m = vec![4, 1];
    m.extend_from_slice(&port.to_be_bytes());
    let ip4 = host.parse::<Ipv4Addr>().ok();
    // SOCKS4a: an invalid 0.0.0.x address asks the proxy to resolve the name.
    m.extend_from_slice(&ip4.map(|i| i.octets()).unwrap_or([0, 0, 0, 1]));
    m.extend_from_slice(u.user.as_deref().unwrap_or("").as_bytes());
    m.push(0);
    if ip4.is_none() {
        m.extend_from_slice(host.as_bytes());
        m.push(0);
    }
    s.write_all(&m).await?;
    let mut r = [0u8; 8];
    s.read_exact(&mut r).await?;
    if r[1] != 0x5a {
        return err(format!("SOCKS4 connect failed (code {})", r[1]));
    }
    Ok(s)
}

/// Opens a tunnel to `host:port` through the upstream (or directly for `None`).
pub async fn open(up: Option<&Upstream>, host: &str, port: u16) -> io::Result<Stream> {
    let fut = async {
        match up {
            None => {
                let tcp = TcpStream::connect((host, port)).await?;
                tcp.set_nodelay(true).ok();
                Ok(Box::new(tcp) as Stream)
            }
            Some(u) => match u.kind {
                Kind::Http | Kind::Https => http_connect(u, host, port).await,
                Kind::Socks5 => socks5(u, host, port).await,
                Kind::Socks4 => socks4(u, host, port).await,
            },
        }
    };
    match tokio::time::timeout(HANDSHAKE_TIMEOUT, fut).await {
        Ok(r) => r,
        Err(_) => err("proxy timed out"),
    }
}

/// Host and port of a request target. Hosts with characters that cannot be in
/// a host name, and port 0, are refused.
fn split_authority(s: &str, default_port: u16) -> Option<(String, u16)> {
    let (host, port) = split_host_port(s, default_port)?;
    (crate::parse::valid_host(&host) && port != 0).then_some((host, port))
}

fn split_host_port(s: &str, default_port: u16) -> Option<(String, u16)> {
    if let Some(rest) = s.strip_prefix('[') {
        let end = rest.find(']')?;
        let port = match rest[end + 1..].strip_prefix(':') {
            Some(p) => p.parse().ok()?,
            None => default_port,
        };
        return Some((rest[..end].to_string(), port));
    }
    match s.rsplit_once(':') {
        Some((h, p)) => Some((h.to_string(), p.parse().ok()?)),
        None => Some((s.to_string(), default_port)),
    }
}

/// Rebuilds a plain-HTTP request head: new request line, hop-by-hop proxy
/// headers dropped, `Connection: close` so each request gets its own tunnel.
fn rewrite_head(head: &str, request_line: &str, extra: &str) -> String {
    let mut out = String::with_capacity(head.len() + extra.len() + 32);
    out.push_str(request_line);
    out.push_str("\r\n");
    for line in head.split("\r\n").skip(1) {
        if line.is_empty() {
            continue;
        }
        let name = line.split(':').next().unwrap_or("").trim().to_ascii_lowercase();
        if matches!(name.as_str(), "proxy-connection" | "connection" | "proxy-authorization" | "keep-alive") {
            continue;
        }
        out.push_str(line);
        out.push_str("\r\n");
    }
    out.push_str(extra);
    out.push_str("Connection: close\r\n\r\n");
    out
}

async fn reply(c: &mut TcpStream, status: &str, msg: &str) {
    let body = format!("Proxy error: {msg}\n");
    let r = format!(
        "HTTP/1.1 {status}\r\nContent-Type: text/plain; charset=utf-8\r\nContent-Length: {}\r\nConnection: close\r\n\r\n{body}",
        body.len()
    );
    let _ = c.write_all(r.as_bytes()).await;
}

async fn handle(mut c: TcpStream, up: Arc<Option<Upstream>>) -> io::Result<()> {
    c.set_nodelay(true).ok();
    let mut buf = Vec::with_capacity(2048);
    let mut tmp = [0u8; 4096];
    let deadline = tokio::time::Instant::now() + HEAD_TIMEOUT;
    let head_end = loop {
        if let Some(p) = buf.windows(4).position(|w| w == b"\r\n\r\n") {
            break p + 4;
        }
        if buf.len() > MAX_HEAD {
            reply(&mut c, "431 Request Header Fields Too Large", "request head too large").await;
            return Ok(());
        }
        let n = match tokio::time::timeout_at(deadline, c.read(&mut tmp)).await {
            Ok(read) => read?,
            Err(_) => return Ok(()),
        };
        if n == 0 {
            return Ok(());
        }
        buf.extend_from_slice(&tmp[..n]);
    };
    // A line break that is not CR LF reads as one line here and as two at the proxy,
    // which is how a header gets smuggled past the filter below.
    let raw = &buf[..head_end];
    let lone = (0..raw.len()).any(|i| match raw[i] {
        b'\r' => raw.get(i + 1) != Some(&b'\n'),
        b'\n' => i == 0 || raw[i - 1] != b'\r',
        _ => false,
    });
    if lone {
        reply(&mut c, "400 Bad Request", "bad request head").await;
        return Ok(());
    }
    let head = String::from_utf8_lossy(&buf[..head_end]).into_owned();
    let leftover = &buf[head_end..];
    let first = head.split("\r\n").next().unwrap_or("");
    // A request line with control characters could smuggle extra header lines to the upstream proxy.
    if first.bytes().any(|b| b < 0x20 || b == 0x7f) {
        reply(&mut c, "400 Bad Request", "bad request line").await;
        return Ok(());
    }
    let mut parts = first.split(' ');
    let (method, target, version) = (parts.next().unwrap_or(""), parts.next().unwrap_or(""), parts.next().unwrap_or("HTTP/1.1"));
    let up_ref = up.as_ref().as_ref();

    let mut remote: Stream = if method.eq_ignore_ascii_case("CONNECT") {
        let Some((host, port)) = split_authority(target, 443) else {
            reply(&mut c, "400 Bad Request", "bad CONNECT target").await;
            return Ok(());
        };
        match open(up_ref, &host, port).await {
            Ok(mut r) => {
                c.write_all(b"HTTP/1.1 200 Connection Established\r\n\r\n").await?;
                r.write_all(leftover).await?;
                r
            }
            Err(e) => {
                reply(&mut c, "502 Bad Gateway", &e.to_string()).await;
                return Ok(());
            }
        }
    } else {
        let Some(rest) = target.strip_prefix("http://").or_else(|| target.strip_prefix("HTTP://")) else {
            reply(&mut c, "400 Bad Request", "only proxy requests are accepted").await;
            return Ok(());
        };
        let (auth, path) = match rest.find(['/', '?']) {
            Some(i) if rest.as_bytes()[i] == b'/' => (&rest[..i], rest[i..].to_string()),
            Some(i) => (&rest[..i], format!("/{}", &rest[i..])),
            None => (rest, "/".to_string()),
        };
        let auth = auth.rsplit('@').next().unwrap_or(auth);
        let Some((host, port)) = split_authority(auth, 80) else {
            reply(&mut c, "400 Bad Request", "bad request target").await;
            return Ok(());
        };
        // HTTP(S) upstreams get the absolute-form request plus credentials;
        // everything else gets a raw tunnel and an origin-form request.
        let via_http = matches!(up_ref, Some(u) if matches!(u.kind, Kind::Http | Kind::Https));
        let opened = match up_ref {
            Some(u) if via_http => match tokio::time::timeout(HANDSHAKE_TIMEOUT, dial_proxy(u)).await {
                Ok(r) => r,
                Err(_) => err("proxy timed out"),
            },
            _ => open(up_ref, &host, port).await,
        };
        let mut r = match opened {
            Ok(r) => r,
            Err(e) => {
                reply(&mut c, "502 Bad Gateway", &e.to_string()).await;
                return Ok(());
            }
        };
        let new_head = match up_ref {
            Some(u) if via_http => rewrite_head(&head, &format!("{method} {target} {version}"), &basic_auth(u)),
            _ => rewrite_head(&head, &format!("{method} {path} {version}"), ""),
        };
        r.write_all(new_head.as_bytes()).await?;
        r.write_all(leftover).await?;
        r
    };
    let _ = tokio::io::copy_bidirectional(&mut c, &mut remote).await;
    Ok(())
}

/// Accept loop. Dropping (aborting) this future drops the `JoinSet`, which
/// aborts every tunnel that belongs to the profile.
pub async fn serve(listener: TcpListener, up: Option<Upstream>) {
    let up = Arc::new(up);
    let mut conns = JoinSet::new();
    loop {
        tokio::select! {
            accepted = listener.accept() => {
                match accepted {
                    // Over the limit the socket is dropped, which closes it.
                    Ok((c, _)) => if conns.len() < MAX_CLIENTS {
                        let up = up.clone();
                        conns.spawn(async move { let _ = handle(c, up).await; });
                    }
                    // Out of file descriptors or similar: wait instead of spinning.
                    Err(_) => tokio::time::sleep(Duration::from_millis(50)).await,
                }
            }
            Some(_) = conns.join_next(), if !conns.is_empty() => {}
        }
    }
}

/// Fetches `http://ip-api.com/json` through the upstream and returns the
/// response body (exit IP and country), used by the "test proxy" button.
pub async fn probe(up: Option<&Upstream>, timeout: Duration) -> io::Result<String> {
    let fut = async {
        let mut s = open(up, "ip-api.com", 80).await?;
        s.write_all(b"GET /json/?fields=status,query,country,countryCode,city,isp,timezone HTTP/1.1\r\nHost: ip-api.com\r\nUser-Agent: curl/8\r\nAccept: */*\r\nConnection: close\r\n\r\n").await?;
        let mut body = Vec::new();
        let mut tmp = [0u8; 2048];
        while body.len() < 16 * 1024 {
            match s.read(&mut tmp).await {
                Ok(0) | Err(_) => break,
                Ok(n) => body.extend_from_slice(&tmp[..n]),
            }
        }
        let text = String::from_utf8_lossy(&body).into_owned();
        match (text.find('{'), text.rfind('}')) {
            (Some(a), Some(b)) if b > a && text.starts_with("HTTP/1.1 200") => Ok(text[a..=b].to_string()),
            _ => err(format!("unexpected reply: {}", text.lines().next().unwrap_or("(empty)"))),
        }
    };
    match tokio::time::timeout(timeout, fut).await {
        Ok(r) => r,
        Err(_) => err("timed out"),
    }
}
