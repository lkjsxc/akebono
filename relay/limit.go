package main

import (
	"errors"
	"net"
	"slices"
	"sync"
	"time"
)

// A front proxy may hide client addresses, so no limit here is per address. They are per credential and
// for all together, and a connection that relays nothing makes room for the next.

// bucket allows rate units a second and burst at once.
type bucket struct {
	mu          sync.Mutex
	rate, burst float64
	used        float64
	at          time.Time
}

func newBucket(rate, burst float64) *bucket { return &bucket{rate: rate, burst: burst, at: time.Now()} }

func (b *bucket) drain() {
	now := time.Now()
	b.used = max(0, b.used-b.rate*now.Sub(b.at).Seconds())
	b.at = now
}

// take reports whether n fit now.
func (b *bucket) take(n int) bool {
	b.mu.Lock()
	defer b.mu.Unlock()
	b.drain()
	if b.used+float64(n) > b.burst {
		return false
	}
	b.used += float64(n)
	return true
}

// guard keeps the relay's listener alive when descriptors run out, which would
// otherwise end the relay for everyone, and closes connections that relay nothing.
type guard struct {
	net.Listener
	mu    sync.Mutex
	conns map[string]*guarded
	idle  []*guarded // Oldest first.
}

type guarded struct {
	net.Conn
	in    *guard
	timer *time.Timer
}

// clientAddress stands for a client that came through a proxy on this machine (RFC 5737, as relayAddress).
var clientAddress = net.IPv4(192, 0, 2, 2)

// RemoteAddr is what TURN tells the client its own address is. Firefox takes no relay that answers with a loopback address,
// which is all that is known behind a proxy. The port still tells clients apart.
func (c *guarded) RemoteAddr() net.Addr {
	if a, ok := c.Conn.RemoteAddr().(*net.TCPAddr); ok && a.IP.IsLoopback() {
		return &net.TCPAddr{IP: clientAddress, Port: a.Port}
	}
	return c.Conn.RemoteAddr()
}

func newGuard(l net.Listener) *guard { return &guard{Listener: l, conns: map[string]*guarded{}} }

func (g *guard) Accept() (net.Conn, error) {
	for {
		conn, err := g.Listener.Accept()
		if errors.Is(err, net.ErrClosed) {
			return nil, err
		}
		if err != nil {
			time.Sleep(50 * time.Millisecond)
			continue
		}
		c := &guarded{Conn: conn, in: g}
		g.mu.Lock()
		full := len(g.conns) >= maxRelayConns
		if full && len(g.idle) == 0 {
			g.mu.Unlock()
			conn.Close()
			continue
		}
		if full || len(g.idle) >= maxRelayIdle {
			g.drop(g.idle[0])
		}
		g.conns[c.RemoteAddr().String()] = c
		g.rest(c)
		g.mu.Unlock()
		return c, nil
	}
}

// rest starts the time a connection may go without an allocation. g.mu is held.
func (g *guard) rest(c *guarded) {
	g.idle = append(g.idle, c)
	c.timer = time.AfterFunc(relayIdle, func() {
		g.mu.Lock()
		defer g.mu.Unlock()
		if slices.Contains(g.idle, c) {
			g.drop(c)
		}
	})
}

// drop forgets a connection and closes it. g.mu is held.
func (g *guard) drop(c *guarded) {
	c.timer.Stop()
	g.idle = slices.DeleteFunc(g.idle, func(other *guarded) bool { return other == c })
	if key := c.RemoteAddr().String(); g.conns[key] == c {
		delete(g.conns, key)
	}
	c.Conn.Close()
}

// works says whether the client at addr has an allocation.
func (g *guard) works(addr net.Addr, yes bool) {
	g.mu.Lock()
	defer g.mu.Unlock()
	c := g.conns[addr.String()]
	if c == nil {
		return
	}
	c.timer.Stop()
	g.idle = slices.DeleteFunc(g.idle, func(other *guarded) bool { return other == c })
	if !yes {
		g.rest(c)
	}
}

func (c *guarded) Close() error {
	c.in.mu.Lock()
	defer c.in.mu.Unlock()
	c.in.drop(c)
	return nil
}
