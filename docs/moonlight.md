# Moonlight as a second way in

`moonlight/` is a host for unmodified Moonlight clients, in plain Kotlin without Android dependencies. The app's `stream/` package
connects it to the screen, the sound and the accessibility service. It speaks H.264, stereo Opus, and the protocol generation that
Moonlight negotiates with Sunshine hosts.

## Where each fact comes from

Sunshine, moonlight-common-c and the Moonlight clients are GPL. None of their source was opened for this work. Everything here comes
from permissively licensed descriptions, or from watching the stock client (Flathub, 6.2.0) talk to this host.

| Fact | Source |
| --- | --- |
| Ports, pairing steps, RTSP messages, control message types, input layouts | Wolf's protocol documentation (Games on Whales, MIT) |
| `serverinfo` elements, touch and pen layouts, ping word, connect number, RTP and frame headers, parity block split, audio parity factors, audio IV | Wolf's source at `77e6276` (MIT) |
| Reed-Solomon matrix: Cauchy, `1 / ((parity + i) xor j)`, polynomial 0x11d | nanors at `19f07b5` (MIT) |
| Control transport | ENet's `protocol.h` (MIT); this module has its own small implementation |
| Certificate layout, AES modes, Opus | RFC 5280, the Java platform, Concentus (BSD) |
| The client opens the RTSP address from `sessionUrl0`, uses the ports from `SETUP`, and sends the ping word on both media ports | Observed |
| A client that sees a wrong PIN stops by itself and never sends its last step | Observed |

## What Moonlight needs, and what Android can give

| Moonlight needs from the host | An Android app, without root |
| --- | --- |
| Announcement on the network, PIN pairing, certificates | Yes |
| Stream setup (RTSP) over TCP; picture, sound and control over UDP | Yes, on ordinary ports |
| Picture in H.264 | Yes, from the device's encoder. H.265, AV1 and HDR are optional for Moonlight and not built |
| Sound in Opus | Yes, except from apps that forbid recording |
| Touch, mouse, keyboard | A mouse becomes a finger: no hovering, and its right button is Back. Typing needs Android 13 |
| Gamepad | **No.** Android offers an app no way to press gamepad buttons |

Sharing must be approved on the device again after a restart or a screen lock, and protected content stays black, as in a browser.

## What is encrypted

| Traffic | Protection |
| --- | --- |
| App list, launch, session key | TLS, both sides checked against the certificates exchanged while pairing |
| Input and other control messages | AES-128-GCM |
| Sound | AES-128-CBC, without authentication |
| Picture | **None** in this version |
| Stream setup (RTSP), `serverinfo`, pairing requests | **None**; pairing protects itself with the PIN |

Weak points of the protocol itself, not of this implementation:
- The control messages use only the low byte of their counter as the GCM nonce, so nonces repeat every 256 messages under one session
  key. Somebody recording the network can learn about input from that. Sunshine's settings page describes optional stronger encryption;
  its wire format is not in the sources above, so it is not built.
- The PIN has four digits. Somebody who sits between the devices *during pairing* can try all of them offline. Pair at home.
- A device on the same network that asks to pair first could be given the PIN another device shows. When two addresses ask at once, both
  are refused; the question names the address that asked.

## Who is answered

The three TCP ports close a connection at once, before reading anything, unless it comes from the device itself or from inside the address
prefix of one of the device's own networks, looked up for each connection. Wi-Fi, Ethernet, a hotspot and a VPN count; mobile data does not. So
a phone's public IPv6 address answers nobody outside its own network. It also means that a client in another subnet is refused, even in the
same house, and so is one behind a VPN that gives the device a prefix of its own address only (/32 or /128). The UDP ports are open only during
a stream and take packets only from the address of the paired client that started it.

So: fine on a trusted local network, not to be exposed to the internet by port forwarding. Carried inside akebono's own encrypted
connection, all of the above is covered.

## Measured

Stock Moonlight 6.2.0 with software decoding, 1280x720, 60 frames a second asked for, H.264. Host and client ran on one desktop, so no real
network lies in between. `moonlight/tools/measure.py` reads the time drawn into each frame back from the client's window; the emulator's clock
is compared with the desktop's first, to within a few milliseconds. Press to picture is a click in the client until the picture shows its effect.

| Ten minutes | Generated picture | Android emulator, software encoder |
| --- | --- | --- |
| Frames a second shown | 60.0 | 11.1 |
| Drawn to shown, median / 99 % / worst | 23.9 / 41.3 / 74.2 ms | 140 / 282 / 817 ms |
| Press to picture, median / worst | 33.4 / 78.2 ms | 255 / 1107 ms |
| Sound, 10 ms windows below 70 % level | 8 of about 61200 | 47 of about 61200, 11 of them silent |

The desktop was busy with other work during the emulator's ten minutes (load about 29 on 16 threads). With a load of 7 to 10 the emulator showed
17 to 18 frames a second, 116 to 119 ms after they were drawn. No device with a hardware encoder has been measured.

With the emulator's network held to 400 kbit/s for five seconds, the picture stalls (4.7 s with a short queue in the network) or runs up to 2.7 s
late (with a long one). It was clean and current again afterwards. The bit rate does not adapt to the network.
