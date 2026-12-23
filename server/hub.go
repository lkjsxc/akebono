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
	maxViewersPerHost = 8
	hostProofLabel    = "akebono-host-v1\n"
)

// Variables only so that tests need not wait this long.
var (
	pingEvery = 25 * time.Second
	writeWait = 15 * time.Second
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

type hostEntry struct {
	*client
	viewers map[string]*client
}

type hub struct {
	mu    sync.Mutex
	hosts map[string]*hostEntry
	relay *relay
	urls  iceURLs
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

	nonce := randomID()
	first := envelope{}
	hello, done := context.WithTimeout(ctx, 15*time.Second)
	err = wsjson.Write(hello, conn, envelope{Type: "nonce", Nonce: nonce})
	if err == nil {
		err = wsjson.Read(hello, conn, &first)
	}
	done()
	if err != nil {
		return
	}
	c := &client{conn: conn, out: make(chan envelope, 64), stop: cancel}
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
	entry := &hostEntry{client: c, viewers: map[string]*client{}}
	h.mu.Lock()
	if old := h.hosts[id]; old != nil {
		old.stop() // The same key reconnected; the newest connection wins.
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
		case "close":
			v.stop()
		}
	}
}

func (h *hub) runViewer(ctx context.Context, id string, c *client) {
	peer := randomID()
	h.mu.Lock()
	entry := h.hosts[id]
	full := entry != nil && len(entry.viewers) >= maxViewersPerHost
	if entry != nil && entry.viewers != nil && !full {
		entry.viewers[peer] = c
	} else {
		entry = nil
	}
	h.mu.Unlock()
	if entry == nil {
		reason := "offline"
		if full {
			reason = "busy"
		}
		wsjson.Write(ctx, c.conn, envelope{Type: reason})
		c.conn.Close(websocket.StatusNormalClosure, reason)
		return
	}
	defer func() {
		h.mu.Lock()
		delete(entry.viewers, peer)
		h.mu.Unlock()
		entry.send(envelope{Type: "viewer-gone", Peer: peer})
	}()
	entry.send(envelope{Type: "viewer", Peer: peer, Ice: h.ice(peer + "h")})
	c.send(envelope{Type: "ready", Ice: h.ice(peer + "v")})
	for {
		var e envelope
		if wsjson.Read(ctx, c.conn, &e) != nil {
			return
		}
		if e.Type == "msg" {
			entry.send(envelope{Type: "msg", Peer: peer, Body: e.Body})
		}
	}
}
