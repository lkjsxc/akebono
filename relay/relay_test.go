package main

import (
	"errors"
	"io"
	"net"
	"syscall"
	"testing"
	"time"

	"github.com/pion/turn/v5"
)

func testRelay(t *testing.T) (*relay, string) {
	t.Helper()
	probe, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	addr := probe.Addr().String()
	probe.Close()
	r, err := startRelay(relayConfig{TCP: addr, Rate: 25e6, Secret: []byte("secret")})
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { r.Close() })
	return r, addr
}

// The app makes the same password from the same name: RoomTest.kt.
func TestPasswordIsTheOneTheAppMakes(t *testing.T) {
	r, _ := testRelay(t)
	if got := r.password("43200:me"); got != "fbSl+kb6tryJ821riAPHitPeMOo=" {
		t.Fatal(got)
	}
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
	r, addr := testRelay(t)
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
	// Another service on this machine is out of reach, in both directions.
	other, err := net.ListenUDP("udp4", &net.UDPAddr{IP: net.IPv4(127, 0, 0, 1)})
	if err != nil {
		t.Fatal(err)
	}
	defer other.Close()
	for _, ip := range []net.IP{relayAddress, net.IPv4(127, 0, 0, 1)} {
		// Refusing would end a browser's connection attempt; the packet must vanish instead.
		if _, err := a.WriteTo([]byte("probe"), &net.UDPAddr{IP: ip, Port: other.LocalAddr().(*net.UDPAddr).Port}); err != nil {
			t.Fatalf("relay refused %v: %v", ip, err)
		}
	}
	other.SetReadDeadline(time.Now().Add(300 * time.Millisecond))
	if n, _, err := other.ReadFrom(buffer); err == nil {
		t.Fatalf("relay reached another service with %q", buffer[:n])
	}
	other.WriteTo([]byte("forged"), &net.UDPAddr{IP: net.IPv4(127, 0, 0, 1), Port: a.LocalAddr().(*net.UDPAddr).Port})
	a.SetReadDeadline(time.Now().Add(300 * time.Millisecond))
	if n, _, err := a.ReadFrom(buffer); err == nil && string(buffer[:n]) == "forged" {
		t.Fatal("another service reached a client")
	}
}

// Firefox refuses a relay that says so, and behind a proxy every client comes from there.
func TestRelayTellsNoClientItIsLoopback(t *testing.T) {
	r, addr := testRelay(t)
	user, password := r.credentials("a")
	conn, err := net.Dial("tcp", addr)
	if err != nil {
		t.Fatal(err)
	}
	defer conn.Close()
	client, err := turn.NewClient(&turn.ClientConfig{TURNServerAddr: addr, STUNServerAddr: addr, Conn: turn.NewSTUNConn(conn), Username: user, Password: password, Realm: realm})
	if err != nil {
		t.Fatal(err)
	}
	defer client.Close()
	if err := client.Listen(); err != nil {
		t.Fatal(err)
	}
	seen, err := client.SendBindingRequest()
	if err != nil {
		t.Fatal(err)
	}
	if host, _, _ := net.SplitHostPort(seen.String()); net.ParseIP(host) == nil || net.ParseIP(host).IsLoopback() {
		t.Fatalf("the client is told it is %v", seen)
	}
}

func TestRelayRejectsExpiredCredentials(t *testing.T) {
	r, addr := testRelay(t)
	r.now = func() time.Time { return time.Now().Add(-2 * credentialTTL) }
	user, password := r.credentials("a")
	r.now = time.Now
	if _, err := allocate(t, addr, user, password); err == nil {
		t.Fatal("expired credentials accepted")
	}
}

func TestOneCredentialIsNotAnOpenTunnel(t *testing.T) {
	r, addr := testRelay(t)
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
	r, addr := testRelay(t)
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
	r, addr := testRelay(t)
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
