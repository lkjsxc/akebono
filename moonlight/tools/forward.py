#!/usr/bin/env python3
"""Proves that Moonlight can be carried by a helper on the viewing device.

forward.py HTTP_PORT NEAR FAR: listens on NEAR and passes the client's three TCP and three
UDP ports to FAR. All six flows cross one single TCP connection between two halves of
this process, as they would cross akebono's own connection. Prints a summary on exit,
including how much of the traffic anybody on the path could read.
"""
import asyncio, collections, signal, struct, sys
base, near, far = int(sys.argv[1]), sys.argv[2], sys.argv[3]
TCP = [base - 5, base, base + 21]; UDP = [base + 9, base + 10, base + 11]
count = collections.Counter()

class Link:
    """Frames: kind, flow number, port, length, data. Kinds: o open, d data, c close, u datagram."""
    def __init__(self, reader, writer, handler): self.r, self.w, self.h = reader, writer, handler
    def send(self, kind, flow, port, data=b''): self.w.write(struct.pack('>cIHI', kind, flow, port, len(data)) + data)
    async def run(self):
        while True:
            kind, flow, port, size = struct.unpack('>cIHI', await self.r.readexactly(11))
            await self.h(kind, flow, port, await self.r.readexactly(size) if size else b'')

async def pump(reader, link, flow, port):
    try:
        while data := await reader.read(65536): link.send(b'd', flow, port, data)
    except ConnectionError: pass
    link.send(b'c', flow, port)

async def main():
    loop = asyncio.get_running_loop(); ready = loop.create_future()
    far_tcp, far_udp, near_tcp, near_udp, near_peer = {}, {}, {}, {}, {}
    async def at_far(kind, flow, port, data):
        if kind == b'o':
            r, w = await asyncio.open_connection(far, port); far_tcp[flow] = w; asyncio.ensure_future(pump(r, fl, flow, port))
        elif kind == b'd' and flow in far_tcp:
            if b'RTSP/1.0' in data: count['readable RTSP requests'] += 1
            if b'clientcert=' in data or b'GET /' in data: count['readable HTTP requests'] += 1
            far_tcp[flow].write(data)
        elif kind == b'c' and flow in far_tcp: far_tcp.pop(flow).close()
        elif kind == b'u':
            if port not in far_udp:
                class Back(asyncio.DatagramProtocol):
                    def datagram_received(self, d, a):
                        count[f'udp {port} to client'] += 1; count[f'bytes {port} to client'] += len(d)
                        if b'\0\0\0\1\x67' in d: count[f'udp {port} with a readable H.264 header'] += 1
                        fl.send(b'u', 0, port, d)
                far_udp[port], _ = await loop.create_datagram_endpoint(Back, remote_addr=(far, port))
            count[f'udp {port} to host'] += 1; far_udp[port].sendto(data)
    async def at_near(kind, flow, port, data):
        if kind == b'd' and flow in near_tcp: near_tcp[flow].write(data)
        elif kind == b'c' and flow in near_tcp: near_tcp.pop(flow).close()
        elif kind == b'u' and port in near_peer: near_udp[port].sendto(data, near_peer[port])
    async def joined(r, w): ready.set_result(Link(r, w, at_far))
    server = await asyncio.start_server(joined, near, 0); r, w = await asyncio.open_connection(*server.sockets[0].getsockname())
    fl = await ready; nl = Link(r, w, at_near)
    number = 0
    def taker(port):
        async def take(r, w):
            nonlocal number; number += 1; flow = number; near_tcp[flow] = w; count[f'tcp {port}'] += 1
            nl.send(b'o', flow, port); await pump(r, nl, flow, port)
        return take
    for port in TCP: await asyncio.start_server(taker(port), near, port)
    for port in UDP:
        class Front(asyncio.DatagramProtocol):
            def __init__(self, port): self.port = port
            def datagram_received(self, d, a): near_peer[self.port] = a; nl.send(b'u', 0, self.port, d)
        near_udp[port], _ = await loop.create_datagram_endpoint(lambda port=port: Front(port), local_addr=(near, port))
    stop = asyncio.Event(); loop.add_signal_handler(signal.SIGTERM, stop.set)
    print('forwarding', flush=True)
    done = [asyncio.ensure_future(fl.run()), asyncio.ensure_future(nl.run()), asyncio.ensure_future(stop.wait())]
    await asyncio.wait(done, return_when=asyncio.FIRST_COMPLETED); print(dict(count), flush=True)
asyncio.run(main())
