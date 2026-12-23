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

So: fine on a trusted local network, not to be exposed to the internet by port forwarding. Carried inside akebono's own encrypted
connection, all of the above is covered.
