package main

import (
	"context"
	"crypto/ecdsa"
	"crypto/elliptic"
	"crypto/rand"
	"crypto/sha256"
	"crypto/x509"
	"encoding/base64"
	"encoding/json"
	"errors"
	"io"
	"net"
	"net/http/httptest"
	"strings"
	"sync"
	"syscall"
	"testing"
	"testing/fstest"
	"time"

	"github.com/coder/websocket"
	"github.com/coder/websocket/wsjson"
)

func newHost(t *testing.T, ctx context.Context, url string) (*websocket.Conn, string) {
	t.Helper()
	key, _ := ecdsa.GenerateKey(elliptic.P256(), rand.Reader)
	host, nonce := dial(t, ctx, url)
	wsjson.Write(ctx, host, hostHello(t, key, nonce))
	return host, read(t, ctx, host, "ready").Host
}

type person struct {
	private *ecdsa.PrivateKey
	key     string
}

func newPerson() person {
	private, _ := ecdsa.GenerateKey(elliptic.P256(), rand.Reader)
	spki, _ := x509.MarshalPKIXPublicKey(&private.PublicKey)
	return person{private, base64.RawURLEncoding.EncodeToString(spki)}
}

// me is paired with every host in these tests.
var me = newPerson()

func (p person) hello(id, nonce string) envelope {
	digest := sha256.Sum256([]byte(viewerProofLabel + nonce + "\n" + id))
	r, s, _ := ecdsa.Sign(rand.Reader, p.private, digest[:])
	raw := make([]byte, 64)
	r.FillBytes(raw[:32])
	s.FillBytes(raw[32:])
	return envelope{Type: "viewer", Host: id, Key: p.key, Sig: base64.RawURLEncoding.EncodeToString(raw)}
}

func (p person) visit(t *testing.T, ctx context.Context, url, id string) *websocket.Conn {
	t.Helper()
	viewer, nonce := dial(t, ctx, url)
	wsjson.Write(ctx, viewer, p.hello(id, nonce))
	return viewer
}

func newViewer(t *testing.T, ctx context.Context, url, id string) *websocket.Conn {
	t.Helper()
	return me.visit(t, ctx, url, id)
}

func TestOnlyPairedViewersReachTheHost(t *testing.T) {
	ctx, cancel := context.WithTimeout(context.Background(), 10*time.Second)
	defer cancel()
	url, _, _ := testServer(t)
	host, id := newHost(t, ctx, url)
	stranger := newPerson()
	read(t, ctx, stranger.visit(t, ctx, url, id), "unpaired")
	// Naming a paired key does not help without that key.
	thief, nonce := dial(t, ctx, url)
	forged := stranger.hello(id, nonce)
	forged.Key = me.key
	wsjson.Write(ctx, thief, forged)
	var e envelope
	if err := wsjson.Read(ctx, thief, &e); websocket.CloseStatus(err) != websocket.StatusPolicyViolation {
		t.Fatalf("a forged proof was accepted: %+v %v", e, err)
	}
	wsjson.Write(ctx, host, envelope{Type: "admit", Keys: []string{me.key}, Open: 60_000})
	time.Sleep(50 * time.Millisecond)
	read(t, ctx, stranger.visit(t, ctx, url, id), "ready")
	read(t, ctx, host, "viewer") // The first the host hears of anyone.
	wsjson.Write(ctx, host, envelope{Type: "admit"})
	time.Sleep(50 * time.Millisecond)
	read(t, ctx, stranger.visit(t, ctx, url, id), "unpaired")
	read(t, ctx, newViewer(t, ctx, url, id), "unpaired") // Removed.
}

// While a pairing link is out anyone with the address may knock. That must cost the owner nothing.
func TestCrowdDuringPairingKeepsNobodyOut(t *testing.T) {
	ctx, cancel := context.WithTimeout(context.Background(), 20*time.Second)
	defer cancel()
	url, _, _ := testServer(t)
	host, id := newHost(t, ctx, url)
	wsjson.Write(ctx, host, envelope{Type: "admit", Keys: []string{me.key}, Open: 60_000})
	time.Sleep(50 * time.Millisecond)
	stranger := newPerson()
	var crowd sync.WaitGroup
	for range 240 {
		crowd.Go(func() {
			c, _, err := websocket.Dial(ctx, url, nil)
			if err != nil {
				return
			}
			defer c.CloseNow()
			var e envelope
			wsjson.Read(ctx, c, &e)
			wsjson.Write(ctx, c, stranger.hello(id, e.Nonce))
			wsjson.Write(ctx, c, envelope{Type: "msg", Body: json.RawMessage(`"` + strings.Repeat("x", 60_000) + `"`)})
			wsjson.Read(ctx, c, &e)
		})
	}
	crowd.Wait()
	viewer := newViewer(t, ctx, url, id)
	read(t, ctx, viewer, "ready")
	from := time.Now()
	wsjson.Write(ctx, viewer, envelope{Type: "msg", Body: json.RawMessage(`"owner"`)})
	for {
		var e envelope
		if err := wsjson.Read(ctx, host, &e); err != nil {
			t.Fatalf("the host was dropped: %v", err)
		}
		if string(e.Body) == `"owner"` {
			break
		}
	}
	if took := time.Since(from); took > time.Second {
		t.Fatalf("the owner waited %v", took)
	}
}

func TestJoinCode(t *testing.T) {
	ctx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
	defer cancel()
	_, r, _ := testServer(t)
	s := httptest.NewServer(routes(newHub(r, iceURLs{}, "a code of enough length"), fstest.MapFS{}))
	defer s.Close()
	url := "ws" + strings.TrimPrefix(s.URL, "http") + "/ws"
	key, _ := ecdsa.GenerateKey(elliptic.P256(), rand.Reader)
	for _, code := range []string{"", "another", "a code of enough length"} {
		host, nonce := dial(t, ctx, url)
		hello := hostHello(t, key, nonce)
		hello.Join = code
		wsjson.Write(ctx, host, hello)
		var e envelope
		err := wsjson.Read(ctx, host, &e)
		if let := err == nil && e.Type == "ready"; let != (code == "a code of enough length") {
			t.Errorf("code %q: %+v %v", code, e, err)
		}
	}
}

// A flood slows the viewer that sends it. It never costs the host its connection.
func TestFloodingViewerCannotDropTheHost(t *testing.T) {
	ctx, cancel := context.WithTimeout(context.Background(), 20*time.Second)
	defer cancel()
	url, _, _ := testServer(t)
	host, id := newHost(t, ctx, url)
	viewer := newViewer(t, ctx, url, id)
	read(t, ctx, viewer, "ready")
	go func() {
		for ctx.Err() == nil && wsjson.Write(ctx, viewer, envelope{Type: "msg", Body: json.RawMessage(`1`)}) == nil {
		}
	}()
	time.Sleep(500 * time.Millisecond) // The host reads nothing meanwhile.
	seen, from := 0, time.Now()
	for time.Since(from) < 2*time.Second {
		var e envelope
		if err := wsjson.Read(ctx, host, &e); err != nil {
			t.Fatalf("host dropped after %d messages: %v", seen, err)
		}
		seen++
	}
	if seen > 100 {
		t.Errorf("%d messages reached the host in two seconds", seen)
	}
}

func TestIdleViewersDoNotKeepTheOwnerOut(t *testing.T) {
	ctx, cancel := context.WithTimeout(context.Background(), 10*time.Second)
	defer cancel()
	url, _, _ := testServer(t)
	host, id := newHost(t, ctx, url)
	wsjson.Write(ctx, host, envelope{Type: "admit", Keys: []string{me.key}, Open: 60_000})
	time.Sleep(50 * time.Millisecond)
	for range maxViewersPerHost + 2 {
		read(t, ctx, newPerson().visit(t, ctx, url, id), "ready")
	}
	read(t, ctx, newViewer(t, ctx, url, id), "ready")
}

func TestRelayIsOfferedOnlyOnceTheHostAccepts(t *testing.T) {
	ctx, cancel := context.WithTimeout(context.Background(), 10*time.Second)
	defer cancel()
	url, _, _ := testServer(t)
	host, id := newHost(t, ctx, url)
	viewer := newViewer(t, ctx, url, id)
	if len(read(t, ctx, viewer, "ready").Ice) != 0 {
		t.Fatal("a stranger was given the relay")
	}
	peer := read(t, ctx, host, "viewer").Peer
	wsjson.Write(ctx, host, envelope{Type: "accept", Peer: peer})
	if got := read(t, ctx, host, "ice"); len(got.Ice) != 1 || got.Peer != peer {
		t.Fatalf("host received %+v", got)
	}
	if len(read(t, ctx, viewer, "ice").Ice) != 1 {
		t.Fatal("viewer got no relay")
	}
}

func TestUnacceptedViewerIsLetGo(t *testing.T) {
	old := acceptWithin
	acceptWithin = 200 * time.Millisecond
	defer func() { acceptWithin = old }()
	ctx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
	defer cancel()
	url, _, _ := testServer(t)
	host, id := newHost(t, ctx, url)
	kept, left := newViewer(t, ctx, url, id), read(t, ctx, host, "viewer").Peer
	wsjson.Write(ctx, host, envelope{Type: "accept", Peer: left})
	read(t, ctx, host, "ice")
	newViewer(t, ctx, url, id)
	other := read(t, ctx, host, "viewer").Peer
	if gone := read(t, ctx, host, "viewer-gone").Peer; gone != other {
		t.Fatal("the accepted viewer was let go")
	}
	wsjson.Write(ctx, kept, envelope{Type: "msg", Body: json.RawMessage(`1`)})
	read(t, ctx, host, "msg")
}

func TestOneCredentialIsNotAnOpenTunnel(t *testing.T) {
	_, r, addr := testServer(t)
	user, password := r.credentials("a")
	for range maxAllocationsPerUser + 2 {
		if _, err := allocate(t, addr, user, password); err != nil {
			t.Fatal(err) // The oldest makes room.
		}
	}
	time.Sleep(100 * time.Millisecond)
	if n := r.server.AllocationCount(); n != maxAllocationsPerUser {
		t.Fatalf("%d allocations for one credential", n)
	}
	user, password = r.credentials("b")
	a, err := allocate(t, addr, user, password)
	if err != nil {
		t.Fatal(err)
	}
	user, password = r.credentials("c")
	b, err := allocate(t, addr, user, password)
	if err != nil {
		t.Fatal(err)
	}
	b.WriteTo([]byte("open"), a.LocalAddr())
	a.WriteTo([]byte("open"), b.LocalAddr())
	const length = time.Second
	go func() {
		for end := time.Now().Add(length); time.Now().Before(end); {
			a.WriteTo(make([]byte, 1200), b.LocalAddr())
		}
	}()
	got, buffer := 0, make([]byte, 1500)
	b.SetReadDeadline(time.Now().Add(length + 500*time.Millisecond))
	for {
		n, _, err := b.ReadFrom(buffer)
		if err != nil {
			break
		}
		got += n
	}
	if most := int(relayBurst + 1.5*relayRate); got == 0 || got > most {
		t.Fatalf("%d bytes passed, at most %d expected", got, most)
	}
}

// A session outlives its credential: only a new allocation needs a current one.
func TestRunningAllocationOutlivesItsCredential(t *testing.T) {
	_, r, addr := testServer(t)
	user, password := r.credentials("a")
	conn, err := allocate(t, addr, user, password)
	if err != nil {
		t.Fatal(err)
	}
	r.now = func() time.Time { return time.Now().Add(2 * credentialTTL) }
	if _, err := conn.WriteTo([]byte("x"), &net.UDPAddr{IP: relayAddress, Port: 9}); err != nil {
		t.Fatalf("a permission was refused: %v", err)
	}
	if _, err := allocate(t, addr, user, password); err == nil {
		t.Fatal("an expired credential made a new allocation")
	}
}

type failingListener struct {
	net.Listener
	failures int
}

func (l *failingListener) Accept() (net.Conn, error) {
	if l.failures > 0 {
		l.failures--
		return nil, &net.OpError{Op: "accept", Err: syscall.EMFILE}
	}
	return l.Listener.Accept()
}

func TestRelaySurvivesRunningOutOfDescriptors(t *testing.T) {
	inner, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	g := newGuard(&failingListener{inner, 3})
	defer g.Close()
	go net.Dial("tcp", inner.Addr().String())
	if _, err := g.Accept(); err != nil {
		t.Fatalf("the accept loop would have ended: %v", err)
	}
	g.Close()
	if _, err := g.Accept(); !errors.Is(err, net.ErrClosed) {
		t.Fatalf("after closing: %v", err)
	}
}

func TestIdleRelayConnectionsMakeRoom(t *testing.T) {
	oldMost, oldIdle := maxRelayConns, relayIdle
	maxRelayConns, relayIdle = 3, 300*time.Millisecond
	defer func() { maxRelayConns, relayIdle = oldMost, oldIdle }()
	_, r, addr := testServer(t)
	user, password := r.credentials("a")
	working, err := allocate(t, addr, user, password)
	if err != nil {
		t.Fatal(err)
	}
	var idle []net.Conn
	for range 4 {
		c, err := net.Dial("tcp", addr)
		if err != nil {
			t.Fatal(err)
		}
		defer c.Close()
		idle = append(idle, c)
		time.Sleep(20 * time.Millisecond)
	}
	closed := func(c net.Conn, within time.Duration) bool {
		c.SetReadDeadline(time.Now().Add(within))
		_, err := c.Read(make([]byte, 1))
		var timeout net.Error
		return err != nil && !(errors.As(err, &timeout) && timeout.Timeout())
	}
	if !closed(idle[0], 100*time.Millisecond) {
		t.Error("the oldest idle connection was kept beyond the limit")
	}
	if !closed(idle[3], time.Second) {
		t.Error("an idle connection was kept beyond its time")
	}
	if _, err := working.WriteTo([]byte("x"), &net.UDPAddr{IP: relayAddress, Port: 9}); err != nil {
		t.Errorf("the working connection was closed: %v", err)
	}
}

func TestIdleRelayConnectionsHaveTheirOwnLimit(t *testing.T) {
	old := maxRelayIdle
	maxRelayIdle = 2
	defer func() { maxRelayIdle = old }()
	inner, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	g := newGuard(inner)
	defer g.Close()
	connect := func() (near, far net.Conn) {
		near, err := net.Dial("tcp", inner.Addr().String())
		if err != nil {
			t.Fatal(err)
		}
		t.Cleanup(func() { near.Close() })
		far, err = g.Accept()
		if err != nil {
			t.Fatal(err)
		}
		return near, far
	}
	working, far := connect()
	g.works(far.RemoteAddr(), true)
	first, _ := connect()
	second, _ := connect()
	connect()
	ended := func(c net.Conn) bool {
		c.SetReadDeadline(time.Now().Add(200 * time.Millisecond))
		_, err := c.Read(make([]byte, 1))
		return errors.Is(err, io.EOF)
	}
	if !ended(first) {
		t.Error("the oldest idle connection was kept beyond the idle limit")
	}
	if ended(second) || ended(working) {
		t.Error("a connection within the limits was closed")
	}
}
