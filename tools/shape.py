"""Impair a local UDP TURN link without changing any system networking.

Run on the viewer's machine with the test TURN server. Point the viewer's TURN
URL at the proxy port. Both endpoints use the same local interface address.
Delays and bit rates apply separately to each direction. Jitter is uniform
around the configured delay. Loss and bandwidth apply to whole UDP payloads.
"""
import argparse
import asyncio
import random
import signal


class Path:
    def __init__(self, opts, rng):
        self.opts, self.rng = opts, rng
        self.available = 0
        self.sent = self.dropped = 0

    def send(self, sock, data, dest=None):
        if self.rng.random() * 100 < self.opts.loss:
            self.dropped += 1
            return
        loop = asyncio.get_running_loop()
        now = loop.time()
        transit = self.opts.delay + self.rng.uniform(-self.opts.jitter, self.opts.jitter)
        self.available = max(now, self.available)
        if self.opts.mbps:
            self.available += len(data) * 8 / (self.opts.mbps * 1e6)
        loop.call_at(self.available + transit / 1000, sock.sendto, data, dest)
        self.sent += 1


class Relay(asyncio.DatagramProtocol):
    def __init__(self, path, front, addr):
        self.path, self.front, self.addr = path, front, addr

    def datagram_received(self, data, addr):
        self.path.send(self.front, data, self.addr)


async def run(opts):
    loop = asyncio.get_running_loop()
    stop = asyncio.Event()
    for sig in (signal.SIGINT, signal.SIGTERM):
        loop.add_signal_handler(sig, stop.set)
    rng = random.Random(opts.seed)
    up, down = Path(opts, rng), Path(opts, rng)
    clients = {}

    async def connect(addr, data):
        if len(clients) >= 8 or addr in clients:
            return
        clients[addr] = None
        sock, _ = await loop.create_datagram_endpoint(
            lambda: Relay(down, front, addr),
            remote_addr=(opts.ip, opts.target))
        clients[addr] = sock
        up.send(sock, data)

    class Front(asyncio.DatagramProtocol):
        def datagram_received(self, data, addr):
            if addr[0] != opts.ip:
                return
            if addr not in clients:
                loop.create_task(connect(addr, data))
            elif clients[addr]:
                up.send(clients[addr], data)

    front, _ = await loop.create_datagram_endpoint(Front, local_addr=(opts.ip, opts.listen))
    try:
        await stop.wait()
    finally:
        front.close()
        for sock in clients.values():
            if sock:
                sock.close()
        print('UDP directions 2, active', int(up.sent > 0) + int(down.sent > 0),
              'scheduled', up.sent, down.sent, 'dropped', up.dropped, down.dropped,
              'complete' if up.sent and down.sent else 'failed: missing traffic')


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('ip')
    parser.add_argument('listen', type=int)
    parser.add_argument('target', type=int)
    parser.add_argument('--delay', type=float, default=0, help='one way, ms')
    parser.add_argument('--jitter', type=float, default=0, help='plus/minus ms')
    parser.add_argument('--loss', type=float, default=0, help='percent')
    parser.add_argument('--mbps', type=float, default=0, help='0 disables shaping')
    parser.add_argument('--seed', type=int, default=1)
    args = parser.parse_args()
    if not (0 <= args.jitter <= args.delay and 0 <= args.loss <= 100 and args.mbps >= 0 and args.target != args.listen):
        parser.error('check delay, jitter, loss, bandwidth and ports')
    asyncio.run(run(args))
