// Command akebono serves the viewer, introduces viewers to hosts and relays
// their encrypted media. It holds no pairing secret and stores nothing.
package main

import (
	"embed"
	"io/fs"
	"log"
	"net/http"
	"os"
	"strconv"
	"strings"
	"time"
)

//go:embed web
var webFiles embed.FS

func env(name, fallback string) string {
	if v := os.Getenv(name); v != "" {
		return v
	}
	return fallback
}

func main() {
	mbit, err := strconv.ParseFloat(env("AKEBONO_RELAY_MBIT", "200"), 64)
	if err != nil || mbit <= 0 {
		log.Fatal("AKEBONO_RELAY_MBIT must be a positive number")
	}
	relay, err := startRelay(relayConfig{
		TCP: env("AKEBONO_TURN_TCP", "127.0.0.1:5349"),
		UDP: os.Getenv("AKEBONO_TURN_UDP"),
		// For everyone together, so that the relay never takes the whole line.
		Rate: mbit * 1e6 / 8,
	})
	if err != nil {
		log.Fatal(err)
	}
	defer relay.Close()

	web, err := fs.Sub(webFiles, "web")
	if err != nil {
		log.Fatal(err)
	}
	hub := newHub(relay, iceURLs{
		STUN:  strings.FieldsFunc(env("AKEBONO_STUN", "stun.cloudflare.com:3478,stun.l.google.com:19302"), func(r rune) bool { return r == ',' }),
		Relay: os.Getenv("AKEBONO_RELAY_URL"),
	}, joinCode())
	server := &http.Server{
		Addr:              env("AKEBONO_HTTP", "127.0.0.1:8080"),
		Handler:           routes(hub, web),
		ReadHeaderTimeout: 10 * time.Second,
		IdleTimeout:       2 * time.Minute,
	}
	log.Printf("akebono listening on %s", server.Addr)
	log.Fatal(server.ListenAndServe())
}

// joinCode decides which devices may register: those built with the same code. Without one any device may,
// and a stranger who registers many of them can then use up the relay.
func joinCode() string {
	file := os.Getenv("AKEBONO_JOIN_FILE")
	if file == "" {
		return ""
	}
	code, err := os.ReadFile(file)
	if err != nil || len(strings.TrimSpace(string(code))) < 16 {
		log.Fatal("AKEBONO_JOIN_FILE must name a readable file with a code of at least 16 characters")
	}
	return strings.TrimSpace(string(code))
}

func routes(hub *hub, web fs.FS) http.Handler {
	mux := http.NewServeMux()
	mux.HandleFunc("GET /healthz", func(w http.ResponseWriter, _ *http.Request) { w.Write([]byte("ok\n")) })
	mux.HandleFunc("GET /ws", hub.serve)
	mux.Handle("GET /", http.FileServerFS(web))
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		h := w.Header()
		h.Set("Content-Security-Policy", "default-src 'none'; script-src 'self'; style-src 'self'; img-src 'self' data:; "+
			"media-src 'self' blob:; connect-src 'self'; manifest-src 'self'; base-uri 'none'; form-action 'none'; frame-ancestors 'none'")
		h.Set("Referrer-Policy", "no-referrer")
		h.Set("X-Content-Type-Options", "nosniff")
		h.Set("Cache-Control", "no-cache")
		mux.ServeHTTP(w, r)
	})
}
