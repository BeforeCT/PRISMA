//! Proxy string parsing. Accepts the formats proxy sellers commonly hand out:
//!
//! - `scheme://user:pass@host:port`, `scheme://host:port`
//! - `host:port`, `host:port:user:pass`, `user:pass:host:port`
//! - `user:pass@host:port`, `host:port@user:pass`
//! - bracketed IPv6 hosts, e.g. `socks5://[2001:db8::1]:1080`
//!
//! Schemes: http, https, socks4, socks4a, socks5, socks5h, socks.

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Kind {
    Http,
    Https,
    Socks4,
    Socks5,
}

impl Kind {
    pub fn scheme(self) -> &'static str {
        match self {
            Kind::Http => "http",
            Kind::Https => "https",
            Kind::Socks4 => "socks4",
            Kind::Socks5 => "socks5",
        }
    }
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Upstream {
    pub kind: Kind,
    pub host: String,
    pub port: u16,
    pub user: Option<String>,
    pub pass: Option<String>,
}

/// Result of parsing: `None` means a direct connection.
pub struct Parsed {
    pub upstream: Option<Upstream>,
    /// Whether the input named its scheme explicitly.
    pub explicit_scheme: bool,
}

/// A host name or IP literal: letters, digits, `.`, `-`, `_`, and for IPv6
/// also `:` and `%`. Anything else (spaces, control characters, `@`, quotes)
/// is not a host, and letting it through would put it into requests and into
/// the stored proxy string.
pub fn valid_host(h: &str) -> bool {
    !h.is_empty() && h.len() <= 253 && h.bytes().all(|b| b.is_ascii_alphanumeric() || matches!(b, b'.' | b'-' | b'_' | b':' | b'%'))
}

fn port_of(s: &str) -> Option<u16> {
    if s.is_empty() || s.len() > 5 || !s.bytes().all(|b| b.is_ascii_digit()) {
        return None;
    }
    s.parse::<u16>().ok().filter(|p| *p != 0)
}

fn host_port(s: &str) -> Option<(String, u16)> {
    if let Some(rest) = s.strip_prefix('[') {
        let end = rest.find(']')?;
        let host = &rest[..end];
        let port = port_of(rest[end + 1..].strip_prefix(':')?)?;
        return (!host.is_empty()).then(|| (host.to_string(), port));
    }
    let (host, port) = s.rsplit_once(':')?;
    let port = port_of(port)?;
    (!host.is_empty() && !host.contains(':') && !host.contains(' ')).then(|| (host.to_string(), port))
}

fn pct_decode(s: &str) -> String {
    let b = s.as_bytes();
    let mut out = Vec::with_capacity(b.len());
    let mut i = 0;
    while i < b.len() {
        if b[i] == b'%' && i + 2 < b.len() {
            let hex = |c: u8| (c as char).to_digit(16);
            if let (Some(h), Some(l)) = (hex(b[i + 1]), hex(b[i + 2])) {
                out.push((h * 16 + l) as u8);
                i += 3;
                continue;
            }
        }
        out.push(b[i]);
        i += 1;
    }
    String::from_utf8_lossy(&out).into_owned()
}

fn pct_encode(s: &str) -> String {
    let mut out = String::with_capacity(s.len());
    for &c in s.as_bytes() {
        if c.is_ascii_alphanumeric() || b"-._~".contains(&c) {
            out.push(c as char);
        } else {
            out.push_str(&format!("%{:02X}", c));
        }
    }
    out
}

fn creds(s: &str, decode: bool) -> (Option<String>, Option<String>) {
    let f = |x: &str| if decode { pct_decode(x) } else { x.to_string() };
    match s.split_once(':') {
        Some((u, p)) => (Some(f(u)), Some(f(p))),
        None if s.is_empty() => (None, None),
        None => (Some(f(s)), None),
    }
}

pub fn parse(input: &str) -> Result<Parsed, String> {
    let s = input.trim();
    if s.is_empty() || s.eq_ignore_ascii_case("direct") || s.eq_ignore_ascii_case("none") {
        return Ok(Parsed { upstream: None, explicit_scheme: true });
    }
    let (kind, rest, explicit) = match s.split_once("://") {
        Some((scheme, rest)) => {
            let kind = match scheme.to_ascii_lowercase().as_str() {
                "http" => Kind::Http,
                "https" => Kind::Https,
                "socks4" | "socks4a" => Kind::Socks4,
                "socks5" | "socks5h" | "socks" => Kind::Socks5,
                other => return Err(format!("unknown proxy scheme: {other}")),
            };
            (kind, rest, true)
        }
        None => (Kind::Http, s, false),
    };
    let rest = rest.split('/').next().unwrap_or("").trim();
    let bad = || format!("cannot parse proxy: {input}");

    let (host, port, user, pass) = if let Some((a, b)) = rest.rsplit_once('@') {
        if let Some((h, p)) = host_port(b) {
            let (u, pw) = creds(a, explicit);
            (h, p, u, pw)
        } else if let Some((h, p)) = host_port(a) {
            let (u, pw) = creds(b, explicit);
            (h, p, u, pw)
        } else {
            return Err(bad());
        }
    } else if rest.starts_with('[') {
        let end = rest.find(']').ok_or_else(bad)?;
        let tail = rest[end + 1..].strip_prefix(':').ok_or_else(bad)?;
        let (port, cred) = match tail.split_once(':') {
            Some((p, c)) => (p, c),
            None => (tail, ""),
        };
        let (u, pw) = creds(cred, false);
        (rest[1..end].to_string(), port_of(port).ok_or_else(bad)?, u, pw)
    } else {
        let parts: Vec<&str> = rest.split(':').collect();
        match parts.len() {
            2 => (parts[0].to_string(), port_of(parts[1]).ok_or_else(bad)?, None, None),
            3 => (parts[0].to_string(), port_of(parts[1]).ok_or_else(bad)?, Some(parts[2].to_string()), None),
            n if n >= 4 => {
                if let Some(p) = port_of(parts[1]) {
                    // host:port:user:pass (password may itself contain ':')
                    (parts[0].to_string(), p, Some(parts[2].to_string()), Some(parts[3..].join(":")))
                } else if let Some(p) = port_of(parts[n - 1]) {
                    // user:pass:host:port
                    (parts[n - 2].to_string(), p, Some(parts[0].to_string()), Some(parts[1..n - 2].join(":")))
                } else {
                    return Err(bad());
                }
            }
            _ => return Err(bad()),
        }
    };
    if !valid_host(&host) {
        return Err(bad());
    }
    // An empty user name is no user name, and a password without a user is not sent.
    let user = user.filter(|u| !u.is_empty());
    let pass = if user.is_some() { pass } else { None };
    Ok(Parsed { upstream: Some(Upstream { kind, host, port, user, pass }), explicit_scheme: explicit })
}

/// Canonical `scheme://user:pass@host:port` form.
pub fn canonical(u: &Upstream) -> String {
    let host = if u.host.contains(':') { format!("[{}]", u.host) } else { u.host.clone() };
    let auth = match (&u.user, &u.pass) {
        (Some(us), Some(pw)) => format!("{}:{}@", pct_encode(us), pct_encode(pw)),
        (Some(us), None) => format!("{}@", pct_encode(us)),
        _ => String::new(),
    };
    format!("{}://{}{}:{}", u.kind.scheme(), auth, host, u.port)
}
