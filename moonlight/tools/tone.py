#!/usr/bin/env python3
"""Checks a recording (s16le, 48 kHz, stereo) of the demo tone: pitch, and every dropout of 10 ms or more."""
import sys, numpy as np
a = np.memmap(sys.argv[1], dtype='<i2', mode='r'); a = a[:len(a) // 2 * 2].reshape(-1, 2)
r = np.array([a[i:i + 480].std(0) for i in range(0, len(a) - 480, 480)]); usual = np.median(r, 0)
first = int(np.argmax(r[:, 0] > usual[0] / 2)); r = r[first:]
part = a[first * 480:][:480000]
peaks = [round(float(np.abs(np.fft.rfft(part[:, c] * np.hanning(len(part)))).argmax() * 48000 / len(part)), 1) for c in (0, 1)]
bad = (r < usual * .7).any(1); per = [int(bad[i:i + 500].sum()) for i in range(0, len(bad), 500)]
silent = int((r < usual * .05).all(1).sum())
print({'dropouts_in_each_5_s': per, 'of_which_fully_silent': silent, 'seconds': round(len(r) / 100, 1), 'peak_hz': peaks, 'level': usual.round().tolist(), 'windows_10ms_with_dropout': int(bad.sum())})
