package main

import (
	"crypto/hmac"
	"crypto/rand"
	"crypto/sha1"
	"encoding/base64"
	"errors"
	"net"
	"strconv"
	"strings"
	"sync"
	"time"

	"github.com/pion/turn/v5"
)

const (
	realm         = "akebono"
	credentialTTL = 12 * time.Hour
)

type relayConfig struct {
	TCP, UDP string
}

type relay struct {
	server *turn.Server
	secret []byte
	now    func() time.Time
}

// startRelay runs TURN. Both peers allocate here, so a client may reach only
// what other clients have allocated. It is therefore not an open proxy.
func startRelay(c relayConfig) (*relay, error) {
	r := &relay{secret: make([]byte, 32), now: time.Now}
	if _, err := rand.Read(r.secret); err != nil {
		return nil, err
	}
	inside := &enclosure{ports: map[int]bool{}}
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
		config.ListenerConfigs = []turn.ListenerConfig{{Listener: l, RelayAddressGenerator: inside, PermissionHandler: anyPeer}}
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
	if !ok || err != nil || r.now().Unix() > unix {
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
}

func (e *enclosure) Validate() error { return nil }

func (e *enclosure) AllocatePacketConn(turn.AllocateListenerConfig) (net.PacketConn, net.Addr, error) {
	conn, err := net.ListenUDP("udp4", &net.UDPAddr{IP: net.IPv4(127, 0, 0, 1)})
	if err != nil {
		return nil, nil, err
	}
	port := conn.LocalAddr().(*net.UDPAddr).Port
	e.mu.Lock()
	e.ports[port] = true
	e.mu.Unlock()
	return &enclosed{conn, e, port}, &net.UDPAddr{IP: relayAddress, Port: port}, nil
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
	in   *enclosure
	port int
}

func (c *enclosed) WriteTo(b []byte, to net.Addr) (int, error) {
	peer, ok := to.(*net.UDPAddr)
	if !ok || !peer.IP.Equal(relayAddress) || !c.in.has(peer.Port) {
		return len(b), nil // Dropped, as a network would.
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
	c.in.mu.Lock()
	delete(c.in.ports, c.port)
	c.in.mu.Unlock()
	return c.UDPConn.Close()
}
