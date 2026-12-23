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
	"net"
	"net/http/httptest"
	"os"
	"regexp"
	"strings"
	"testing"
	"testing/fstest"
	"time"

	"github.com/coder/websocket"
	"github.com/coder/websocket/wsjson"
	"github.com/pion/turn/v5"
)

func testServer(t *testing.T) (string, *relay, string) {
	t.Helper()
	probe, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	addr := probe.Addr().String()
	probe.Close()
	r, err := startRelay(relayConfig{TCP: addr, IP: net.ParseIP("127.0.0.1")})
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { r.Close() })
	s := httptest.NewServer(routes(newHub(r, iceURLs{Relay: "turns:x"}), fstest.MapFS{"index.html": {Data: []byte("hi")}}))
	t.Cleanup(s.Close)
	return "ws" + strings.TrimPrefix(s.URL, "http") + "/ws", r, addr
}

func dial(t *testing.T, ctx context.Context, url string) (*websocket.Conn, string) {
	t.Helper()
	c, _, err := websocket.Dial(ctx, url, nil)
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { c.CloseNow() })
	return c, read(t, ctx, c, "nonce").Nonce
}

func read(t *testing.T, ctx context.Context, c *websocket.Conn, want string) envelope {
	t.Helper()
	var e envelope
	if err := wsjson.Read(ctx, c, &e); err != nil {
		t.Fatalf("waiting for %q: %v", want, err)
	}
	if e.Type != want {
		t.Fatalf("got %q, want %q", e.Type, want)
	}
	return e
}

func hostHello(t *testing.T, key *ecdsa.PrivateKey, nonce string) envelope {
	t.Helper()
	spki, err := x509.MarshalPKIXPublicKey(&key.PublicKey)
	if err != nil {
		t.Fatal(err)
	}
	digest := sha256.Sum256([]byte(hostProofLabel + nonce))
	sig, err := ecdsa.SignASN1(rand.Reader, key, digest[:])
	if err != nil {
		t.Fatal(err)
	}
	enc := base64.RawURLEncoding.EncodeToString
	return envelope{Type: "host", Key: enc(spki), Sig: enc(sig)}
}

func TestIntroducesViewerToHost(t *testing.T) {
	ctx, cancel := context.WithTimeout(context.Background(), 10*time.Second)
	defer cancel()
	url, _, _ := testServer(t)
	key, _ := ecdsa.GenerateKey(elliptic.P256(), rand.Reader)
	host, nonce := dial(t, ctx, url)
	wsjson.Write(ctx, host, hostHello(t, key, nonce))
	id := read(t, ctx, host, "ready").Host

	viewer, _ := dial(t, ctx, url)
	wsjson.Write(ctx, viewer, envelope{Type: "viewer", Host: id})
	if len(read(t, ctx, viewer, "ready").Ice) != 1 {
		t.Fatal("viewer got no relay")
	}
	peer := read(t, ctx, host, "viewer").Peer
	wsjson.Write(ctx, viewer, envelope{Type: "msg", Body: json.RawMessage(`{"a":1}`)})
	if got := read(t, ctx, host, "msg"); got.Peer != peer || string(got.Body) != `{"a":1}` {
		t.Fatalf("host received %+v", got)
	}
	wsjson.Write(ctx, host, envelope{Type: "msg", Peer: peer, Body: json.RawMessage(`2`)})
	if got := read(t, ctx, viewer, "msg"); string(got.Body) != "2" {
		t.Fatalf("viewer received %s", got.Body)
	}
	viewer.CloseNow()
	read(t, ctx, host, "viewer-gone")
}

func TestRejectsReplayedHostProof(t *testing.T) {
	ctx, cancel := context.WithTimeout(context.Background(), 10*time.Second)
	defer cancel()
	url, _, _ := testServer(t)
	key, _ := ecdsa.GenerateKey(elliptic.P256(), rand.Reader)
	_, old := dial(t, ctx, url)
	host, _ := dial(t, ctx, url)
	wsjson.Write(ctx, host, hostHello(t, key, old))
	var e envelope
	if err := wsjson.Read(ctx, host, &e); websocket.CloseStatus(err) != websocket.StatusPolicyViolation {
		t.Fatalf("replayed proof accepted: %+v %v", e, err)
	}
}

func TestOfflineHost(t *testing.T) {
	ctx, cancel := context.WithTimeout(context.Background(), 10*time.Second)
	defer cancel()
	url, _, _ := testServer(t)
	viewer, _ := dial(t, ctx, url)
	wsjson.Write(ctx, viewer, envelope{Type: "viewer", Host: "nobody"})
	read(t, ctx, viewer, "offline")
}

func allocate(t *testing.T, addr, user, password string) (net.PacketConn, error) {
	t.Helper()
	conn, err := net.Dial("tcp", addr)
	if err != nil {
		t.Fatal(err)
	}
	c, err := turn.NewClient(&turn.ClientConfig{TURNServerAddr: addr, Conn: turn.NewSTUNConn(conn), Username: user, Password: password, Realm: realm})
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { c.Close(); conn.Close() })
	if err := c.Listen(); err != nil {
		t.Fatal(err)
	}
	return c.Allocate()
}

func TestRelayCarriesPeersAndNothingElse(t *testing.T) {
	_, r, addr := testServer(t)
	user, password := r.credentials("a")
	a, err := allocate(t, addr, user, password)
	if err != nil {
		t.Fatal(err)
	}
	user, password = r.credentials("b")
	b, err := allocate(t, addr, user, password)
	if err != nil {
		t.Fatal(err)
	}
	b.WriteTo([]byte("open"), a.LocalAddr())
	if _, err := a.WriteTo([]byte("frame"), b.LocalAddr()); err != nil {
		t.Fatal(err)
	}
	b.SetReadDeadline(time.Now().Add(5 * time.Second))
	buffer := make([]byte, 100)
	n, _, err := b.ReadFrom(buffer)
	if err != nil || string(buffer[:n]) != "frame" {
		t.Fatalf("relayed %q, %v", buffer[:n], err)
	}
	if _, err := a.WriteTo([]byte("x"), &net.UDPAddr{IP: net.ParseIP("192.0.2.1"), Port: 53}); err == nil {
		t.Fatal("relay accepted a destination outside itself")
	}
}

func TestRelayRejectsExpiredCredentials(t *testing.T) {
	_, r, addr := testServer(t)
	r.now = func() time.Time { return time.Now().Add(-2 * credentialTTL) }
	user, password := r.credentials("a")
	r.now = time.Now
	if _, err := allocate(t, addr, user, password); err == nil {
		t.Fatal("expired credentials accepted")
	}
}

func TestIdleConnectionStillDelivers(t *testing.T) {
	old := writeWait
	writeWait = 100 * time.Millisecond
	defer func() { writeWait = old }()
	ctx, cancel := context.WithTimeout(context.Background(), 10*time.Second)
	defer cancel()
	url, _, _ := testServer(t)
	key, _ := ecdsa.GenerateKey(elliptic.P256(), rand.Reader)
	host, nonce := dial(t, ctx, url)
	wsjson.Write(ctx, host, hostHello(t, key, nonce))
	id := read(t, ctx, host, "ready").Host
	time.Sleep(3 * writeWait)
	viewer, _ := dial(t, ctx, url)
	wsjson.Write(ctx, viewer, envelope{Type: "viewer", Host: id})
	read(t, ctx, host, "viewer")
}

// The binary must carry our notice and the licence of every module in it. tools/licenses writes the file.
func TestLicensesAreServed(t *testing.T) {
	served, err := webFiles.ReadFile("web/licenses.txt")
	if err != nil {
		t.Fatal(err)
	}
	notice, err := os.ReadFile("../NOTICE")
	if err != nil {
		t.Fatal(err)
	}
	if !strings.HasPrefix(string(served), string(notice)) {
		t.Error("licenses.txt does not begin with NOTICE")
	}
	mod, err := os.ReadFile("go.mod")
	if err != nil {
		t.Fatal(err)
	}
	for _, m := range regexp.MustCompile(`(?m)^(?:require )?\s*(\S+\.\S+/\S+ v\S+)`).FindAllStringSubmatch(string(mod), -1) {
		if !strings.Contains(string(served), "== "+m[1]) {
			t.Errorf("no licence for %s", m[1])
		}
	}
}
