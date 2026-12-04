//! Hostile input for the proxy parser. The release build aborts the whole app
//! on a panic, so "returns an error" and "panics" are very different outcomes.

use prismacore::parse::{canonical, parse};

/// Small deterministic generator, so a failure can be reproduced.
struct Rng(u64);

impl Rng {
    fn next(&mut self) -> u64 {
        self.0 ^= self.0 << 13;
        self.0 ^= self.0 >> 7;
        self.0 ^= self.0 << 17;
        self.0
    }
    fn below(&mut self, n: usize) -> usize {
        (self.next() % n as u64) as usize
    }
}

const ATOMS: &[&str] = &[
    ":", "@", "[", "]", "/", "//", "://", ".", "%", "%zz", "%41", "%", "%4", "#", "?", " ", "\t", "\n", "\0", "é", "😀", "\u{202E}", "\u{A0}",
    "a", "Z", "0", "9", "65535", "65536", "99999", "0.0.0.0", "::1", "fe80::1%eth0", "socks5", "http", "https", "socks4", "socks4a", "socks5h",
    "direct", "none", "user", "pass", "-", "_", "\\", "\"", "'", "{", "}", ",", ";", "=", "&", "\r", "host.example", "127.0.0.1", "8080",
];

fn junk(rng: &mut Rng, max: usize) -> String {
    let n = rng.below(max);
    let mut s = String::new();
    for _ in 0..n {
        s.push_str(ATOMS[rng.below(ATOMS.len())]);
    }
    s
}

/// A proxy in one of the accepted shapes, sometimes with a junk piece spliced in.
fn shaped(rng: &mut Rng) -> String {
    const SCHEMES: &[&str] = &["", "http://", "https://", "socks4://", "socks5://", "socks5h://", "SOCKS5://", "ftp://"];
    const HOSTS: &[&str] = &["1.2.3.4", "gw.proxy.example", "a-b_c.example", "[2001:db8::1]", "[::1]", "localhost", "xn--bcher-kva.example"];
    const PORTS: &[&str] = &["80", "1080", "65535", "1", "0", "65536", "8080"];
    const USERS: &[&str] = &["user", "u%40x", "üser", "user-1_2", ""];
    const PASSES: &[&str] = &["pass", "p:a:s:s", "p%3Aw", "😀", ""];
    let (scheme, host, port) = (SCHEMES[rng.below(SCHEMES.len())], HOSTS[rng.below(HOSTS.len())], PORTS[rng.below(PORTS.len())]);
    let (user, pass) = (USERS[rng.below(USERS.len())], PASSES[rng.below(PASSES.len())]);
    let mut s = match rng.below(6) {
        0 => format!("{scheme}{host}:{port}"),
        1 => format!("{scheme}{user}:{pass}@{host}:{port}"),
        2 => format!("{scheme}{host}:{port}:{user}:{pass}"),
        3 => format!("{scheme}{user}:{pass}:{host}:{port}"),
        4 => format!("{scheme}{host}:{port}@{user}:{pass}"),
        _ => format!("  {scheme}{user}@{host}:{port}/path?x=1  "),
    };
    if rng.below(4) == 0 {
        let mut at = rng.below(s.len() + 1);
        while !s.is_char_boundary(at) {
            at -= 1;
        }
        s.insert_str(at, ATOMS[rng.below(ATOMS.len())]);
    }
    s
}

#[test]
fn parser_never_panics_and_never_mistakes_text_for_no_proxy() {
    let mut rng = Rng(0x9E37_79B9_7F4A_7C15);
    let (mut ok, mut bad, mut direct) = (0u32, 0u32, 0u32);
    for i in 0..300_000 {
        let s = if i % 2 == 0 { shaped(&mut rng) } else { junk(&mut rng, if i % 1001 == 0 { 4000 } else { 24 }) };
        match parse(&s) {
            Ok(p) => match p.upstream {
                Some(u) => {
                    ok += 1;
                    assert!(u.port != 0, "port 0 accepted from {s:?}");
                    assert!(prismacore::parse::valid_host(&u.host), "host {:?} accepted from {s:?}", u.host);
                    for part in [&u.user, &u.pass].into_iter().flatten() {
                        assert!(part.len() <= s.len(), "credential longer than the input {s:?}");
                    }
                    // The canonical form parses back to the same proxy.
                    let c = canonical(&u);
                    let again = parse(&c).unwrap_or_else(|e| panic!("canonical {c:?} of {s:?} does not parse: {e}"));
                    assert_eq!(Some(c.clone()), again.upstream.as_ref().map(canonical), "canonical form of {s:?} is not stable");
                }
                None => {
                    direct += 1;
                    let t = s.trim();
                    // Only blank text and the two keywords may mean "no proxy".
                    assert!(
                        t.is_empty() || t.eq_ignore_ascii_case("direct") || t.eq_ignore_ascii_case("none"),
                        "{s:?} was read as no proxy"
                    );
                }
            },
            Err(_) => bad += 1,
        }
    }
    // The generator must reach all three outcomes, or the test proves nothing.
    assert!(ok > 10_000 && bad > 10_000 && direct > 100, "ok={ok} bad={bad} direct={direct}");
    println!("parser fuzz: accepted={ok} rejected={bad} no-proxy={direct}");
}

#[test]
fn every_byte_boundary_of_awkward_text_is_handled() {
    // Cutting multi-byte text at every character boundary catches slicing mistakes.
    let samples = [
        "socks5://пользователь:пароль@[2001:db8::1]:1080",
        "http://😀:😀😀@host.example:8080/путь?x=1",
        "[::1]:8080:üser:päss",
        "üser:päss@host.example:65535",
        "host.example:8080:user:pa:ss:with:colons",
        "socks4a://%F0%9F%98%80@1.2.3.4:1",
    ];
    for s in samples {
        let cuts: Vec<usize> = s.char_indices().map(|(i, _)| i).chain([s.len()]).collect();
        for &a in &cuts {
            for &b in &cuts {
                if a <= b {
                    let _ = parse(&s[a..b]);
                }
            }
        }
    }
}
