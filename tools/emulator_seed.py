"""Writes SQL that seeds the app database with 1000 profiles for emulator tests.

Profiles 1-3 are the functional cases (SOCKS5 with auth through the host at
10.0.2.2, wrong password, no proxy); the rest only fill the list.
"""
import sys

rows = [
    ("Uji SOCKS5 auth", "socks5://user:secret@10.0.2.2:1080", "https://example.com"),
    ("Uji sandi salah", "socks5://user:wrong@10.0.2.2:1080", "https://example.com"),
    ("Uji tanpa proxy", "", "https://example.com"),
]
rows += [(f"Profil {i}", f"http://u{i}:p{i}@10.9.{i // 250}.{i % 250}:8080", "") for i in range(4, 1001)]

with open(sys.argv[1], "w") as f:
    f.write("BEGIN;\n")
    for name, proxy, home in rows:
        f.write(f"INSERT INTO profiles(name, proxy, home) VALUES('{name}', '{proxy}', '{home}');\n")
    f.write("COMMIT;\n")
