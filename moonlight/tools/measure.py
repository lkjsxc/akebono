#!/usr/bin/env python3
"""Watches the demo picture in a Moonlight window and reports delay and pacing.

measure.py SECONDS TOP [--press | --click]. TOP is the window row where the picture begins.
Delay: when the barcode of a new frame is first seen on screen, minus the wall-clock
time drawn into it. Host and client must share a clock. With --press, a key goes in
through XTEST every 0.7 s, with --click a mouse button, and the time until the patch changes colour is recorded.
"""
import ctypes as C, json, os, sys, time

seconds, top, press, click = float(sys.argv[1]), int(sys.argv[2]), '--press' in sys.argv or '--click' in sys.argv, '--click' in sys.argv
X = C.CDLL('libX11.so.6'); T = C.CDLL('libXtst.so.6')
class Image(C.Structure):
    _fields_ = [('width', C.c_int), ('height', C.c_int), ('xoffset', C.c_int), ('format', C.c_int), ('data', C.POINTER(C.c_ubyte)),
                ('byte_order', C.c_int), ('unit', C.c_int), ('bit_order', C.c_int), ('pad', C.c_int), ('depth', C.c_int), ('line', C.c_int), ('bpp', C.c_int)]
X.XOpenDisplay.restype = C.c_void_p
X.XDefaultRootWindow.argtypes = [C.c_void_p]; X.XDefaultRootWindow.restype = C.c_ulong
X.XGetImage.argtypes = [C.c_void_p, C.c_ulong, C.c_int, C.c_int, C.c_uint, C.c_uint, C.c_ulong, C.c_int]; X.XGetImage.restype = C.POINTER(Image)
X.XFlush.argtypes = [C.c_void_p]; X.XKeysymToKeycode.argtypes = [C.c_void_p, C.c_ulong]
T.XTestFakeButtonEvent.argtypes = T.XTestFakeKeyEvent.argtypes = [C.c_void_p, C.c_uint, C.c_int, C.c_ulong]
destroy = X.XDestroyImage; destroy.argtypes = [C.POINTER(Image)]
d = X.XOpenDisplay(os.environ['DISPLAY'].encode()); root = X.XDefaultRootWindow(d); key = X.XKeysymToKeycode(d, ord('a'))

def row(y):
    image = X.XGetImage(d, root, 0, y, 512, 1, 0xffffffff, 2)
    p = image.contents.data; v = [p[(b * 16 + 8) * 4 + 1] for b in range(32)]; destroy(image); return v

def spread(v):
    v = sorted(v); n = len(v)
    return None if not n else {'n': n, 'median': round(v[n // 2], 1), 'p95': round(v[int(n * .95)], 1), 'p99': round(v[int(n * .99)], 1), 'worst': round(v[-1], 1)}

seen, delays, stamps, arrivals, torn, reaction = None, [], [], [], 0, []
began = time.time(); patch = row(top + 64)[2] > 128; waiting = None; due = began + 1
while (now := time.time()) - began < seconds:
    bits = row(top + 16); now = time.time()
    if seen is None and now - began > 5: sys.exit('no time code at this row')
    if all(b < 60 or b > 190 for b in bits):
        stamp = sum((b > 128) << (31 - i) for i, b in enumerate(bits))
        if stamp != seen:
            late = ((int(now * 1000) - stamp) + 2**31) % 2**32 - 2**31 + now * 1000 % 1
            if 0 <= late < 5000: delays.append(late); stamps.append(stamp); arrivals.append(now * 1000)
            else: torn += 1
            seen = stamp
    if press:
        if waiting is None and now >= due:
            waiting = time.time()
            for down in (1, 0): T.XTestFakeButtonEvent(d, 1, down, 0) if click else T.XTestFakeKeyEvent(d, key, down, 0)
            X.XFlush(d)
        elif waiting is not None:
            if (row(top + 64)[2] > 128) != patch:
                patch = not patch; reaction.append((time.time() - waiting) * 1000); waiting = None; due = time.time() + .7 + (len(reaction) * 37 % 100) / 1000
            elif now - waiting > 2: reaction.append(2000.0); waiting = None; due = now + .7
    time.sleep(.0005)
gaps = [b - a for a, b in zip(arrivals, arrivals[1:])]; steps = [(b - a + 2**31) % 2**32 - 2**31 for a, b in zip(stamps, stamps[1:])]; drawn = [s for s in steps if s > 0]
usual = sorted(drawn)[len(drawn) // 2] if drawn else 0
print(json.dumps({'seconds': round(arrivals[-1] / 1000 - arrivals[0] / 1000, 1) if arrivals else 0, 'shown_fps': round(len(gaps) / sum(gaps) * 1000, 2) if gaps else 0,
    'delay_ms': spread(delays), 'gap_ms': spread(gaps), 'frames_not_shown': sum(max(0, round(g / usual) - 1) for g in drawn) if usual else None,
    'gaps_over_50ms': sum(g > 50 for g in gaps), 'gaps_over_100ms': sum(g > 100 for g in gaps), 'unreadable': torn, 'went_back': len(steps) - len(drawn), 'press_to_picture_ms': spread(reaction)}))
