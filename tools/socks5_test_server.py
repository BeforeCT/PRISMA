"""Minimal SOCKS5 server with username/password auth, for testing a profile's proxy.

Usage: python socks5_test_server.py PORT USER PASS
Prints one line per CONNECT so you can see which hosts went through the proxy.
"""
import asyncio
import ipaddress
import sys

PORT, USER, PASS = int(sys.argv[1]), sys.argv[2].encode(), sys.argv[3].encode()


async def pipe(reader, writer):
    try:
        while data := await reader.read(65536):
            writer.write(data)
            await writer.drain()
    except OSError:
        pass
    finally:
        writer.close()


async def handle(reader, writer):
    try:
        _, n = await reader.readexactly(2)
        methods = await reader.readexactly(n)
        if 2 not in methods:
            writer.write(b"\x05\xff")
            print("REJECT no-auth client", flush=True)
            return writer.close()
        writer.write(b"\x05\x02")
        _, ulen = await reader.readexactly(2)
        user = await reader.readexactly(ulen)
        pw = await reader.readexactly((await reader.readexactly(1))[0])
        ok = user == USER and pw == PASS
        writer.write(b"\x01\x00" if ok else b"\x01\x01")
        if not ok:
            print("REJECT bad credentials", flush=True)
            return writer.close()
        _, _, _, atyp = await reader.readexactly(4)
        if atyp == 1:
            host = str(ipaddress.ip_address(await reader.readexactly(4)))
        elif atyp == 4:
            host = str(ipaddress.ip_address(await reader.readexactly(16)))
        else:
            host = (await reader.readexactly((await reader.readexactly(1))[0])).decode()
        port = int.from_bytes(await reader.readexactly(2), "big")
        print(f"CONNECT {host}:{port}", flush=True)
        try:
            r2, w2 = await asyncio.wait_for(asyncio.open_connection(host, port), 20)
        except (OSError, asyncio.TimeoutError):
            writer.write(b"\x05\x05\x00\x01" + bytes(6))
            return writer.close()
        writer.write(b"\x05\x00\x00\x01" + bytes(6))
        await asyncio.gather(pipe(reader, w2), pipe(r2, writer))
    except (asyncio.IncompleteReadError, OSError):
        writer.close()


async def main():
    server = await asyncio.start_server(handle, "0.0.0.0", PORT)
    async with server:
        await server.serve_forever()


asyncio.run(main())
