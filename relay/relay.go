package main

import (
	"crypto/hmac"
	"crypto/sha1"
	"encoding/base64"
	"errors"
	"net"
	"slices"
	"strconv"
	"strings"
	"sync"
	"time"

	"github.com/pion/stun/v4"
	"github.com/pion/turn/v5"
)

const (
	realm         = "akebono"
	credentialTTL = 12 * time.Hour // For a new allocation; a running one outlives it.
	// A device allocates once for each of its networks, over UDP and over TCP.
	maxAllocationsPerUser = 8
	// Bytes a second, in one direction, for one end of one session. The picture is limited to 1.5 MB/s.
	relayRate  = 3e6
	relayBurst = 1 << 20
)

// Variables only so that tests need not fill them.
var (
	maxRelayConns = 1024
	maxRelayIdle  = 256 // Of those, connections without an allocation.
	relayIdle     = 30 * time.Second
)

type relayConfig struct {
	TCP, UDP string
	// Bytes a second for all sessions together.
	Rate float64
	// Shared with the app, which makes credentials from it as this does (what coturn calls use-auth-secret).
	Secret []byte
}

type relay struct {
	server *turn.Server
	secret []byte
	now    func() time.Time
	inside *enclosure
}

// startRelay runs TURN. Both peers allocate here, so a client may reach only
// what other clients have allocated. It is therefore not an open proxy.
func startRelay(c relayConfig) (*relay, error) {
	r := &relay{secret: c.Secret, now: time.Now}
	inside := &enclosure{ports: map[int]bool{}, users: map[string]*user{}, all: newBucket(c.Rate, c.Rate/2)}
	r.inside = inside
	// Peers also try each other's own addresses here. Refusing those makes a
	// browser give up before the relayed pair exists, so they are accepted and
	// lead nowhere: the enclosure drops the packets.
	anyPeer := turn.DefaultPermissionHandler
	config := turn.ServerConfig{Realm: realm, AuthHandler: r.authenticate}
	if c.TCP != "" {
		l, err := net.Listen("tcp", c.TCP)
		if err != nil {
			return nil, err
		}
		g := newGuard(l)
		config.EventHandler.OnAllocationCreated = func(from, _ net.Addr, _, _, _ string, _ net.Addr, _ int) { g.works(from, true) }
		config.EventHandler.OnAllocationDeleted = func(from, _ net.Addr, _, _, _ string) { g.works(from, false) }
		config.ListenerConfigs = []turn.ListenerConfig{{Listener: g, RelayAddressGenerator: inside, PermissionHandler: anyPeer}}
	}
	if c.UDP != "" {
		p, err := net.ListenPacket("udp", c.UDP)
		if err != nil {
			return nil, err
		}
		config.PacketConnConfigs = []turn.PacketConnConfig{{PacketConn: p, RelayAddressGenerator: inside, PermissionHandler: anyPeer}}
	}
	if c.TCP == "" && c.UDP == "" {
		return nil, errors.New("relay needs a TCP or UDP address")
	}
	var err error
	r.server, err = turn.NewServer(config)
	return r, err
}

func (r *relay) Close() error { return r.server.Close() }

func (r *relay) password(user string) string {
	mac := hmac.New(sha1.New, r.secret)
	mac.Write([]byte(user))
	return base64.StdEncoding.EncodeToString(mac.Sum(nil))
}

func (r *relay) credentials(id string) (user, password string) {
	user = strconv.FormatInt(r.now().Add(credentialTTL).Unix(), 10) + ":" + id
	return user, r.password(user)
}

func (r *relay) authenticate(a *turn.RequestAttributes) (string, []byte, bool) {
	expiry, _, ok := strings.Cut(a.Username, ":")
	unix, err := strconv.ParseInt(expiry, 10, 64)
	if !ok || err != nil {
		return "", nil, false
	}
	if r.now().Unix() > unix && (a.Method == stun.MethodAllocate || !r.inside.knows(a.Username)) {
		return "", nil, false
	}
	return a.Username, turn.GenerateAuthKey(a.Username, realm, r.password(a.Username)), true
}

// relayAddress is what clients are told. It is reserved for documentation
// (RFC 5737), so it names no real machine and gives away nothing about this one.
// A loopback address would be the honest one, but browsers refuse those.
var relayAddress = net.IPv4(192, 0, 2, 1)

// enclosure gives each allocation a loopback socket that can exchange packets
// only with other allocations, never with anything else listening here.
type enclosure struct {
	mu    sync.Mutex
	ports map[int]bool
	users map[string]*user
	all   *bucket
}

// user is whoever holds one credential: one end of one session.
type user struct {
	allocations []*enclosed // Oldest first.
	bytes       *bucket
}

func (e *enclosure) knows(id string) bool {
	e.mu.Lock()
	defer e.mu.Unlock()
	return e.users[id] != nil
}

// enter returns what must make room: a phone that changed networks leaves dead allocations behind.
func (e *enclosure) enter(c *enclosed) (oldest *enclosed) {
	e.mu.Lock()
	defer e.mu.Unlock()
	u := e.users[c.id]
	if u == nil {
		u = &user{bytes: newBucket(relayRate, relayBurst)}
		e.users[c.id] = u
	}
	if len(u.allocations) >= maxAllocationsPerUser {
		oldest = u.allocations[0]
	}
	u.allocations = append(u.allocations, c)
	c.bytes = u.bytes
	e.ports[c.port] = true
	return oldest
}

func (e *enclosure) leave(c *enclosed) {
	e.mu.Lock()
	defer e.mu.Unlock()
	delete(e.ports, c.port)
	u := e.users[c.id]
	u.allocations = slices.DeleteFunc(u.allocations, func(other *enclosed) bool { return other == c })
	if len(u.allocations) == 0 {
		delete(e.users, c.id)
	}
}

func (e *enclosure) Validate() error { return nil }

func (e *enclosure) AllocatePacketConn(c turn.AllocateListenerConfig) (net.PacketConn, net.Addr, error) {
	conn, err := net.ListenUDP("udp4", &net.UDPAddr{IP: net.IPv4(127, 0, 0, 1)})
	if err != nil {
		return nil, nil, err
	}
	port := conn.LocalAddr().(*net.UDPAddr).Port
	mine := &enclosed{UDPConn: conn, in: e, port: port, id: c.UserID}
	if oldest := e.enter(mine); oldest != nil {
		oldest.Close() // Its reader then ends the allocation.
	}
	return mine, &net.UDPAddr{IP: relayAddress, Port: port}, nil
}

func (e *enclosure) AllocateListener(turn.AllocateListenerConfig) (net.Listener, net.Addr, error) {
	return nil, nil, errors.New("only UDP is relayed")
}

func (e *enclosure) AllocateConn(turn.AllocateConnConfig) (net.Conn, error) {
	return nil, errors.New("only UDP is relayed")
}

func (e *enclosure) has(port int) bool {
	e.mu.Lock()
	defer e.mu.Unlock()
	return e.ports[port]
}

type enclosed struct {
	*net.UDPConn
	in    *enclosure
	port  int
	id    string
	bytes *bucket
	once  sync.Once
}

func (c *enclosed) WriteTo(b []byte, to net.Addr) (int, error) {
	peer, ok := to.(*net.UDPAddr)
	if !ok || !peer.IP.Equal(relayAddress) || !c.in.has(peer.Port) {
		return len(b), nil // Dropped, as a network would.
	}
	if !c.bytes.take(len(b)) || !c.in.all.take(len(b)) {
		return len(b), nil // As a full link would.
	}
	return c.UDPConn.WriteToUDP(b, &net.UDPAddr{IP: net.IPv4(127, 0, 0, 1), Port: peer.Port})
}

func (c *enclosed) ReadFrom(b []byte) (int, net.Addr, error) {
	for {
		n, from, err := c.UDPConn.ReadFromUDP(b)
		if err != nil {
			return n, nil, err
		}
		if c.in.has(from.Port) {
			return n, &net.UDPAddr{IP: relayAddress, Port: from.Port}, nil
		}
	}
}

func (c *enclosed) Close() error {
	c.once.Do(func() { c.in.leave(c) })
	return c.UDPConn.Close()
}
