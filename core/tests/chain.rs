//! End-to-end tests: client -> local forwarder -> mock upstream proxy -> mock origin.

use prismacore::parse::{canonical, parse, Kind};
use std::io::{Read, Write};
use std::net::{Shutdown, TcpListener, TcpStream};
use std::thread;

fn read_head(s: &mut TcpStream) -> String {
    let mut head = Vec::new();
    let mut b = [0u8; 1];
    while !head.ends_with(b"\r\n\r\n") {
        if s.read(&mut b).unwrap_or(0) == 0 {
            break;
        }
        head.push(b[0]);
    }
    String::from_utf8_lossy(&head).into_owned()
}

fn pipe(a: TcpStream, b: TcpStream) {
    let (mut a2, mut b2) = (a.try_clone().unwrap(), b.try_clone().unwrap());
    let (mut a, mut b) = (a, b);
    thread::spawn(move || {
        let _ = std::io::copy(&mut a2, &mut b2);
        let _ = b2.shutdown(Shutdown::Write);
    });
    let _ = std::io::copy(&mut b, &mut a);
    let _ = a.shutdown(Shutdown::Write);
}

fn spawn_server(f: impl Fn(TcpStream) + Send + Sync + 'static) -> u16 {
    let l = TcpListener::bind("127.0.0.1:0").unwrap();
    let port = l.local_addr().unwrap().port();
    let f = std::sync::Arc::new(f);
    thread::spawn(move || {
        for c in l.incoming().flatten() {
            let f = f.clone();
            thread::spawn(move || f(c));
        }
    });
    port
}

/// Origin: replies `hello <request-target>` and echoes whether a proxy header leaked.
fn origin() -> u16 {
    spawn_server(|mut c| {
        let head = read_head(&mut c);
        let target = head.split(' ').nth(1).unwrap_or("?").to_string();
        let leaked = head.to_ascii_lowercase().contains("proxy-");
        let body = format!("hello {target} leaked={leaked}");
        let _ = write!(c, "HTTP/1.1 200 OK\r\nContent-Length: {}\r\nConnection: close\r\n\r\n{body}", body.len());
    })
}

fn socks5_mock(creds: Option<(&'static str, &'static str)>) -> u16 {
    spawn_server(move |mut c| {
        let mut h = [0u8; 2];
        c.read_exact(&mut h).unwrap();
        let mut methods = vec![0u8; h[1] as usize];
        c.read_exact(&mut methods).unwrap();
        if let Some((user, pass)) = creds {
            if !methods.contains(&2) {
                let _ = c.write_all(&[5, 0xff]);
                return;
            }
            c.write_all(&[5, 2]).unwrap();
            let mut b = [0u8; 2];
            c.read_exact(&mut b).unwrap();
            let mut u = vec![0u8; b[1] as usize];
            c.read_exact(&mut u).unwrap();
            c.read_exact(&mut b[..1]).unwrap();
            let mut p = vec![0u8; b[0] as usize];
            c.read_exact(&mut p).unwrap();
            let ok = u == user.as_bytes() && p == pass.as_bytes();
            c.write_all(&[1, if ok { 0 } else { 1 }]).unwrap();
            if !ok {
                return;
            }
        } else {
            c.write_all(&[5, 0]).unwrap();
        }
        let mut r = [0u8; 4];
        c.read_exact(&mut r).unwrap();
        let host = match r[3] {
            1 => {
                let mut a = [0u8; 4];
                c.read_exact(&mut a).unwrap();
                std::net::Ipv4Addr::from(a).to_string()
            }
            3 => {
                let mut l = [0u8; 1];
                c.read_exact(&mut l).unwrap();
                let mut d = vec![0u8; l[0] as usize];
                c.read_exact(&mut d).unwrap();
                String::from_utf8(d).unwrap()
            }
            _ => panic!("atyp"),
        };
        let mut p = [0u8; 2];
        c.read_exact(&mut p).unwrap();
        let t = TcpStream::connect((host.as_str(), u16::from_be_bytes(p))).unwrap();
        c.write_all(&[5, 0, 0, 1, 0, 0, 0, 0, 0, 0]).unwrap();
        pipe(c, t);
    })
}

fn socks4_mock() -> u16 {
    spawn_server(|mut c| {
        let mut r = [0u8; 8];
        c.read_exact(&mut r).unwrap();
        let mut b = [0u8; 1];
        let mut read_cstr = |c: &mut TcpStream| {
            let mut v = Vec::new();
            loop {
                c.read_exact(&mut b).unwrap();
                if b[0] == 0 {
                    break;
                }
                v.push(b[0]);
            }
            String::from_utf8(v).unwrap()
        };
        let _user = read_cstr(&mut c);
        let host = if r[4..7] == [0, 0, 0] && r[7] != 0 {
            read_cstr(&mut c)
        } else {
            std::net::Ipv4Addr::new(r[4], r[5], r[6], r[7]).to_string()
        };
        let t = TcpStream::connect((host.as_str(), u16::from_be_bytes([r[2], r[3]]))).unwrap();
        c.write_all(&[0, 0x5a, 0, 0, 0, 0, 0, 0]).unwrap();
        pipe(c, t);
    })
}

/// HTTP proxy; `auth` is the expected `Proxy-Authorization` value.
fn http_mock(auth: Option<&'static str>) -> u16 {
    spawn_server(move |mut c| {
        let head = read_head(&mut c);
        if let Some(a) = auth {
            if !head.contains(&format!("Proxy-Authorization: {a}\r\n")) {
                let _ = c.write_all(b"HTTP/1.1 407 Proxy Authentication Required\r\nContent-Length: 0\r\n\r\n");
                return;
            }
        }
        let mut it = head.split(' ');
        let (method, target) = (it.next().unwrap(), it.next().unwrap());
        if method == "CONNECT" {
            let t = TcpStream::connect(target).unwrap();
            c.write_all(b"HTTP/1.1 200 OK\r\n\r\n").unwrap();
            pipe(c, t);
        } else {
            let rest = target.strip_prefix("http://").unwrap();
            let (hostport, path) = rest.split_at(rest.find('/').unwrap());
            let mut t = TcpStream::connect(hostport).unwrap();
            write!(t, "{method} {path} HTTP/1.1\r\nHost: {hostport}\r\nConnection: close\r\n\r\n").unwrap();
            pipe(c, t);
        }
    })
}

fn get_plain(local: u16, origin: u16, path: &str) -> String {
    let mut c = TcpStream::connect(("127.0.0.1", local)).unwrap();
    write!(c, "GET http://localhost:{origin}{path} HTTP/1.1\r\nHost: localhost:{origin}\r\nProxy-Connection: keep-alive\r\n\r\n").unwrap();
    let mut out = String::new();
    let _ = c.read_to_string(&mut out);
    out
}

fn get_connect(local: u16, origin: u16, path: &str) -> String {
    let mut c = TcpStream::connect(("127.0.0.1", local)).unwrap();
    write!(c, "CONNECT localhost:{origin} HTTP/1.1\r\nHost: localhost:{origin}\r\n\r\n").unwrap();
    let head = read_head(&mut c);
    if !head.starts_with("HTTP/1.1 200") {
        let mut rest = String::new();
        let _ = c.read_to_string(&mut rest);
        return head + &rest;
    }
    write!(c, "GET {path} HTTP/1.1\r\nHost: localhost:{origin}\r\n\r\n").unwrap();
    let mut out = String::new();
    let _ = c.read_to_string(&mut out);
    out
}

fn roundtrip(proxy: &str) {
    let o = origin();
    let local = prismacore::start(proxy).expect("start");
    let a = get_plain(local, o, "/plain");
    assert!(a.contains("hello /plain leaked=false"), "{proxy} plain: {a}");
    let b = get_connect(local, o, "/tunnel");
    assert!(b.contains("hello /tunnel leaked=false"), "{proxy} connect: {b}");
    prismacore::stop(local);
    assert!(TcpStream::connect(("127.0.0.1", local)).is_err(), "listener still open after stop");
}

#[test]
fn direct() {
    roundtrip("");
}

#[test]
fn socks5_no_auth() {
    roundtrip(&format!("socks5://127.0.0.1:{}", socks5_mock(None)));
}

#[test]
fn socks5_auth_all_spellings() {
    let p = socks5_mock(Some(("user", "p@ss:w")));
    roundtrip(&format!("socks5://user:p%40ss%3Aw@127.0.0.1:{p}"));
    let q = socks5_mock(Some(("user", "secret")));
    roundtrip(&format!("socks5://127.0.0.1:{q}:user:secret"));
    roundtrip(&format!("socks5://user:secret:127.0.0.1:{q}"));
    roundtrip(&format!("socks5://127.0.0.1:{q}@user:secret"));
}

#[test]
fn socks4a() {
    roundtrip(&format!("socks4://127.0.0.1:{}", socks4_mock()));
}

#[test]
fn http_no_auth() {
    roundtrip(&format!("127.0.0.1:{}", http_mock(None)));
}

#[test]
fn http_auth() {
    // base64("user:secret")
    let p = http_mock(Some("Basic dXNlcjpzZWNyZXQ="));
    roundtrip(&format!("http://user:secret@127.0.0.1:{p}"));
    roundtrip(&format!("127.0.0.1:{p}:user:secret"));
}

#[test]
fn wrong_password_fails_closed() {
    let o = origin();
    for proxy in [
        format!("socks5://user:bad@127.0.0.1:{}", socks5_mock(Some(("user", "secret")))),
        format!("http://user:bad@127.0.0.1:{}", http_mock(Some("Basic dXNlcjpzZWNyZXQ="))),
        "socks5://127.0.0.1:1".to_string(), // nothing listens here
    ] {
        let local = prismacore::start(&proxy).unwrap();
        let b = get_connect(local, o, "/x");
        assert!(b.starts_with("HTTP/1.1 502"), "{proxy}: {b}");
        assert!(!b.contains("hello"), "{proxy} reached the origin: {b}");
        let a = get_plain(local, o, "/x");
        assert!(!a.contains("hello"), "{proxy} reached the origin: {a}");
        prismacore::stop(local);
    }
}

#[test]
fn parser_formats() {
    let c = |s: &str| canonical(&parse(s).unwrap().upstream.unwrap());
    assert_eq!(c("1.2.3.4:8080"), "http://1.2.3.4:8080");
    assert_eq!(c("1.2.3.4:8080:u:p"), "http://u:p@1.2.3.4:8080");
    assert_eq!(c("u:p:1.2.3.4:8080"), "http://u:p@1.2.3.4:8080");
    assert_eq!(c("u:p@1.2.3.4:8080"), "http://u:p@1.2.3.4:8080");
    assert_eq!(c("1.2.3.4:8080@u:p"), "http://u:p@1.2.3.4:8080");
    assert_eq!(c("socks5h://u:p@host.example:1080/"), "socks5://u:p@host.example:1080");
    assert_eq!(c("SOCKS4A://host.example:1080"), "socks4://host.example:1080");
    assert_eq!(c("https://u:p%40x@proxy.example:443"), "https://u:p%40x@proxy.example:443");
    assert_eq!(c("socks5://[2001:db8::1]:1080"), "socks5://[2001:db8::1]:1080");
    assert_eq!(c("gate.example:7000:user-zone-id:pa:ss"), "http://user-zone-id:pa%3Ass@gate.example:7000");
    assert_eq!(parse("socks5://u:p@h:1").unwrap().upstream.unwrap().kind, Kind::Socks5);
    assert!(parse("").unwrap().upstream.is_none());
    assert!(!parse("1.2.3.4:80").unwrap().explicit_scheme);
    assert!(parse("ftp://1.2.3.4:80").is_err());
    assert!(parse("just-a-host").is_err());
    assert!(parse("1.2.3.4:99999").is_err());
}

/// What a client that is not the browser can do to a forwarder is bounded: it listens only
/// on this device, a head with a lone line break is refused, and clients beyond the limit
/// are turned away while the ones being served go on.
#[test]
fn forwarder_listens_on_this_device_only_and_bounds_its_clients() {
    use std::io::{Read, Write};
    use std::net::TcpStream;
    assert!(prismacore::start_on("", "0.0.0.0").is_err());
    assert!(prismacore::start_on("", "192.168.1.5").is_err());
    assert!(prismacore::start_on("", "not an address").is_err());
    let port = prismacore::start_on("", "127.83.19.7").expect("a loopback address other than .1");
    // It answers on the address it was given and on no other.
    assert!(TcpStream::connect(("127.0.0.1", port)).is_err());
    let ask = |head: &[u8]| {
        let mut s = TcpStream::connect(("127.83.19.7", port)).unwrap();
        s.set_read_timeout(Some(std::time::Duration::from_secs(10))).unwrap();
        s.write_all(head).unwrap();
        let mut out = String::new();
        let _ = s.read_to_string(&mut out);
        out
    };
    for head in [&b"GET http://127.0.0.1:9/ HTTP/1.1\r\nA: b\nProxy-Authorization: x\r\n\r\n"[..], b"GET http://127.0.0.1:9/ HTTP/1.1\r\nA: b\rX: y\r\n\r\n"] {
        let got = ask(head);
        assert!(got.starts_with("HTTP/1.1 400"), "{got}");
        assert!(!got.contains("Prisma"), "{got}");
    }
    // Idle clients up to the limit are kept; the ones after it are closed at once.
    let idle: Vec<TcpStream> = (0..700).map(|_| TcpStream::connect(("127.83.19.7", port)).unwrap()).collect();
    std::thread::sleep(std::time::Duration::from_millis(500));
    let mut closed = 0;
    for s in &idle {
        s.set_read_timeout(Some(std::time::Duration::from_millis(20))).unwrap();
        let mut b = [0u8; 1];
        if matches!((&*s).read(&mut b), Ok(0)) {
            closed += 1;
        }
    }
    assert!((150..=250).contains(&closed), "closed {closed} of 700");
    drop(idle);
    std::thread::sleep(std::time::Duration::from_millis(300));
    assert!(ask(b"GET http://127.0.0.1:9/ HTTP/1.1\r\n\r\n").starts_with("HTTP/1.1 502"));
    prismacore::stop(port);
}
