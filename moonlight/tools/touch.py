#!/usr/bin/env python3
"""Presses a virtual touchscreen in a private KWin through its fake input protocol.

touch.py SOCKET x1,y1 x2,y2 [...]: one finger goes down at the first point, moves
through the rest and lifts; then two fingers tap together. Start KWin with
KWIN_WAYLAND_NO_PERMISSION_CHECKS=1 and never point this at a real session.
"""
import os, socket, struct, sys, time
s = socket.socket(socket.AF_UNIX); s.connect(sys.argv[1]); s.settimeout(3)
def send(obj, op, body=b''): s.sendall(struct.pack('<IHH', obj, op, 8 + len(body)) + body)
def text(t): b = t.encode() + b'\0'; return struct.pack('<I', len(b)) + b + b'\0' * (-len(b) % 4)
fixed = lambda v: struct.pack('<i', int(v * 256))
send(1, 1, struct.pack('<I', 2)); send(1, 0, struct.pack('<I', 3))  # get_registry -> 2, sync -> 3
buffer, found, synced = b'', None, False
while not synced:
    buffer += s.recv(65536)
    while len(buffer) >= 8:
        obj, op, size = struct.unpack('<IHH', buffer[:8])
        if len(buffer) < size: break
        body, buffer = buffer[8:size], buffer[size:]
        if obj == 2 and op == 0:
            name, n = struct.unpack('<II', body[:8])
            if body[8:8 + n - 1] == b'org_kde_kwin_fake_input': found = name, struct.unpack('<I', body[-4:])[0]
        elif obj == 3: synced = True
if not found: sys.exit('no fake input: is this the private KWin?')
send(2, 0, struct.pack('<I', found[0]) + text('org_kde_kwin_fake_input') + struct.pack('<II', min(found[1], 4), 4))
send(4, 0, text('touch.py') + text('test'))
points = [tuple(map(float, p.split(','))) for p in sys.argv[2:]]
def down(i, p): send(4, 4, struct.pack('<I', i) + fixed(p[0]) + fixed(p[1]))
def move(i, p): send(4, 5, struct.pack('<I', i) + fixed(p[0]) + fixed(p[1]))
def up(i): send(4, 6, struct.pack('<I', i))
def frame(): send(4, 8); time.sleep(.05)
# The first touch makes the touchscreen appear; the client can only listen to it afterwards.
down(0, (1, 1)); frame(); up(0); frame(); time.sleep(.5)
down(0, points[0]); frame()
for p in points[1:]: move(0, p); frame()
up(0); frame(); time.sleep(.3)
down(0, points[0]); down(1, points[-1]); frame(); up(0); up(1); frame(); time.sleep(.2)
