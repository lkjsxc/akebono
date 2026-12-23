package main

import (
	"context"
	"crypto/ecdsa"
	"crypto/elliptic"
	"crypto/rand"
	"crypto/sha256"
	"crypto/x509"
	"encoding/base32"
	"encoding/base64"
	"encoding/json"
	"errors"
	"net/http"
	"strings"
	"sync"
	"time"

	"github.com/coder/websocket"
	"github.com/coder/websocket/wsjson"
)

const (
	maxMessage        = 64 << 10
	maxViewersPerHost = 8 // Accepted ones, and as many again that wait to be.
	maxArriving       = 256
	maxHosts          = 2000
	hostProofLabel    = "akebono-host-v1\n"
)

// Variables only so that tests need not wait this long.
var (
	pingEvery = 25 * time.Second
	writeWait = 15 * time.Second
	// How long a viewer may take to prove itself to the host.
	acceptWithin = 30 * time.Second
)

// envelope is everything the server understands. Body passes between host and
// viewer unread; its authenticity is checked by the two ends, not here.
type envelope struct {
	Type  string          `json:"t"`
	Host  string          `json:"host,omitempty"`
	Peer  string          `json:"peer,omitempty"`
	Key   string          `json:"key,omitempty"`
	Sig   string          `json:"sig,omitempty"`
	Nonce string          `json:"nonce,omitempty"`
	Ice   []iceServer     `json:"ice,omitempty"`
	Body  json.RawMessage `json:"body,omitempty"`
}

type iceServer struct {
	URLs       []string `json:"urls"`
	Username   string   `json:"username,omitempty"`
	Credential string   `json:"credential,omitempty"`
}

// iceURLs: STUN servers learn the two ends' addresses, never the content.
type iceURLs struct {
	STUN  []string
	Relay string
}

type client struct {
	conn *websocket.Conn
	out  chan envelope
	stop context.CancelFunc
}

// send never blocks the sender: a peer that cannot keep up is dropped.
func (c *client) send(e envelope) {
	select {
	case c.out <- e:
	default:
		c.stop()
	}
}

// offer is send for a sender that should pay for a full queue itself.
func (c *client) offer(e envelope) bool {
	select {
	case c.out <- e:
		return true
	default:
		return false
	}
}

type viewer struct {
	*client
	accepted bool
}

type hostEntry struct {
	*client
	viewers map[string]*viewer
	waiting queue
	// What viewers the host has not accepted may send it, together.
	strangers *bucket
}

type hub struct {
	mu       sync.Mutex
	hosts    map[string]*hostEntry
	arriving queue
	relay    *relay
	urls     iceURLs
}

func newHub(r *relay, urls iceURLs) *hub {
	return &hub{hosts: map[string]*hostEntry{}, relay: r, urls: urls}
}

func (h *hub) ice(id string) []iceServer {
	user, password := h.relay.credentials(id)
	var servers []iceServer
	for _, address := range h.urls.STUN {
		servers = append(servers, iceServer{URLs: []string{"stun:" + address}})
	}
	if h.urls.Relay != "" {
		servers = append(servers, iceServer{URLs: []string{h.urls.Relay}, Username: user, Credential: password})
	}
	return servers
}

func randomID() string {
	b := make([]byte, 16)
	rand.Read(b)
	return base64.RawURLEncoding.EncodeToString(b)
}

// hostID is the address of a host: 130 bits of its public key's hash. A viewer
// that knows the address can therefore recognise the key.
func hostID(spki []byte) string {
	sum := sha256.Sum256(spki)
	return strings.ToLower(base32.StdEncoding.WithPadding(base32.NoPadding).EncodeToString(sum[:]))[:26]
}

func verifyHost(key, sig, nonce string) (string, error) {
	spki, err := base64.RawURLEncoding.DecodeString(key)
	if err != nil {
		return "", err
	}
	parsed, err := x509.ParsePKIXPublicKey(spki)
	if err != nil {
		return "", err
	}
	public, ok := parsed.(*ecdsa.PublicKey)
	if !ok || public.Curve != elliptic.P256() {
		return "", errors.New("host key is not P-256")
	}
	der, err := base64.RawURLEncoding.DecodeString(sig)
	if err != nil {
		return "", err
	}
	digest := sha256.Sum256([]byte(hostProofLabel + nonce))
	if !ecdsa.VerifyASN1(public, digest[:], der) {
		return "", errors.New("host signature does not match")
	}
	return hostID(spki), nil
}

func (h *hub) serve(w http.ResponseWriter, r *http.Request) {
	// Accept rejects cross-origin browsers. The host app sends no Origin.
	conn, err := websocket.Accept(w, r, nil)
	if err != nil {
		return
	}
	defer conn.CloseNow()
	conn.SetReadLimit(maxMessage)
	ctx, cancel := context.WithCancel(r.Context())
	defer cancel()

	c := &client{conn: conn, out: make(chan envelope, 64), stop: cancel}
	h.mu.Lock()
	h.arriving.add(c, maxArriving)
	h.mu.Unlock()
	arrived := func() {
		h.mu.Lock()
		h.arriving.remove(c)
		h.mu.Unlock()
	}
	nonce := randomID()
	first := envelope{}
	hello, done := context.WithTimeout(ctx, 15*time.Second)
	err = wsjson.Write(hello, conn, envelope{Type: "nonce", Nonce: nonce})
	if err == nil {
		err = wsjson.Read(hello, conn, &first)
	}
	done()
	arrived()
	if err != nil {
		return
	}
	go c.write(ctx)

	switch first.Type {
	case "host":
		id, err := verifyHost(first.Key, first.Sig, nonce)
		if err != nil {
			conn.Close(websocket.StatusPolicyViolation, "host proof rejected")
			return
		}
		h.runHost(ctx, id, c)
	case "viewer":
		h.runViewer(ctx, first.Host, c)
	default:
		conn.Close(websocket.StatusPolicyViolation, "unknown role")
	}
}

func (c *client) write(ctx context.Context) {
	defer c.stop()
	ping := time.NewTicker(pingEvery)
	defer ping.Stop()
	// The limit covers one write, never the wait for something to write.
	limited := func(write func(context.Context) error) error {
		step, done := context.WithTimeout(ctx, writeWait)
		defer done()
		return write(step)
	}
	for {
		var err error
		select {
		case <-ctx.Done():
			return
		case e := <-c.out:
			err = limited(func(step context.Context) error { return wsjson.Write(step, c.conn, e) })
		case <-ping.C:
			err = limited(c.conn.Ping)
		}
		if err != nil {
			return
		}
	}
}

func (h *hub) runHost(ctx context.Context, id string, c *client) {
	entry := &hostEntry{client: c, viewers: map[string]*viewer{}, strangers: newBucket(32<<10, 256<<10)}
	h.mu.Lock()
	if old := h.hosts[id]; old != nil {
		old.stop() // The same key reconnected; the newest connection wins.
	} else if len(h.hosts) >= maxHosts {
		h.mu.Unlock()
		c.conn.Close(websocket.StatusTryAgainLater, "full")
		return
	}
	h.hosts[id] = entry
	h.mu.Unlock()
	defer func() {
		h.mu.Lock()
		if h.hosts[id] == entry {
			delete(h.hosts, id)
		}
		viewers := entry.viewers
		entry.viewers = nil
		h.mu.Unlock()
		for _, v := range viewers {
			v.send(envelope{Type: "host-gone"})
		}
	}()
	c.send(envelope{Type: "ready", Host: id})
	for {
		var e envelope
		if wsjson.Read(ctx, c.conn, &e) != nil {
			return
		}
		h.mu.Lock()
		v := entry.viewers[e.Peer]
		h.mu.Unlock()
		if v == nil {
			continue
		}
		switch e.Type {
		case "msg":
			v.send(envelope{Type: "msg", Body: e.Body})
		case "accept":
			h.accept(entry, e.Peer, v)
		case "close":
			v.stop()
		}
	}
}

// accept: the host has checked who this viewer is. Only now do the two get the relay.
func (h *hub) accept(entry *hostEntry, peer string, v *viewer) {
	h.mu.Lock()
	accepted := 0
	for _, other := range entry.viewers {
		if other.accepted {
			accepted++
		}
	}
	full := !v.accepted && accepted >= maxViewersPerHost
	again := v.accepted
	if !full {
		v.accepted = true
		entry.waiting.remove(v.client)
	}
	h.mu.Unlock()
	if again {
		return
	}
	if full {
		v.send(envelope{Type: "busy"})
		return
	}
	entry.send(envelope{Type: "ice", Peer: peer, Ice: h.ice(peer + "h")})
	v.send(envelope{Type: "ice", Ice: h.ice(peer + "v")})
}

func (h *hub) runViewer(ctx context.Context, id string, c *client) {
	peer, v := randomID(), &viewer{client: c}
	h.mu.Lock()
	entry := h.hosts[id]
	if entry != nil && entry.viewers != nil {
		entry.viewers[peer] = v
		entry.waiting.add(c, maxViewersPerHost)
	} else {
		entry = nil
	}
	h.mu.Unlock()
	if entry == nil {
		wsjson.Write(ctx, c.conn, envelope{Type: "offline"})
		c.conn.Close(websocket.StatusNormalClosure, "offline")
		return
	}
	defer func() {
		h.mu.Lock()
		delete(entry.viewers, peer)
		entry.waiting.remove(c)
		h.mu.Unlock()
		entry.send(envelope{Type: "viewer-gone", Peer: peer})
	}()
	accepted := func() bool {
		h.mu.Lock()
		defer h.mu.Unlock()
		return v.accepted
	}
	defer time.AfterFunc(acceptWithin, func() {
		if !accepted() {
			c.stop()
		}
	}).Stop()
	entry.send(envelope{Type: "viewer", Peer: peer})
	c.send(envelope{Type: "ready"})
	// Slowing the sender keeps the host's queue from filling, and its data plan from emptying.
	messages, bytes := newBucket(10, 40), newBucket(8<<10, 64<<10)
	for {
		var e envelope
		if wsjson.Read(ctx, c.conn, &e) != nil {
			return
		}
		messages.wait(ctx, 1)
		bytes.wait(ctx, len(e.Body))
		if !accepted() {
			entry.strangers.wait(ctx, len(e.Body)+200)
		}
		if e.Type == "msg" && !entry.offer(envelope{Type: "msg", Peer: peer, Body: e.Body}) {
			return
		}
	}
}
