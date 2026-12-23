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
	"time"

	"github.com/pion/turn/v5"
)

const (
	realm         = "akebono"
	credentialTTL = 12 * time.Hour
)

type relayConfig struct {
	TCP, UDP string
	IP       net.IP
}

type relay struct {
	server *turn.Server
	secret []byte
	now    func() time.Time
}

// startRelay runs TURN. Both peers allocate here, so the only destination a
// client may reach is the relay itself. It is therefore not an open proxy.
func startRelay(c relayConfig) (*relay, error) {
	r := &relay{secret: make([]byte, 32), now: time.Now}
	if _, err := rand.Read(r.secret); err != nil {
		return nil, err
	}
	generator := func() turn.RelayAddressGenerator {
		return &turn.RelayAddressGeneratorStatic{RelayAddress: c.IP, Address: c.IP.String()}
	}
	onlySelf := func(_ net.Addr, peer net.IP) bool { return peer.Equal(c.IP) }
	config := turn.ServerConfig{Realm: realm, AuthHandler: r.authenticate}
	if c.TCP != "" {
		l, err := net.Listen("tcp", c.TCP)
		if err != nil {
			return nil, err
		}
		config.ListenerConfigs = []turn.ListenerConfig{{Listener: l, RelayAddressGenerator: generator(), PermissionHandler: onlySelf}}
	}
	if c.UDP != "" {
		p, err := net.ListenPacket("udp", c.UDP)
		if err != nil {
			return nil, err
		}
		config.PacketConnConfigs = []turn.PacketConnConfig{{PacketConn: p, RelayAddressGenerator: generator(), PermissionHandler: onlySelf}}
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
