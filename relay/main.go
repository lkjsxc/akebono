// Command akebono-relay passes on encrypted pictures between an akebono device and its viewers when their networks allow no direct
// connection. It is optional, cannot read what it carries, and connects its own users only to each other.
package main

import (
	_ "embed"
	"fmt"
	"log"
	"os"
	"strconv"
	"strings"
)

//go:embed licenses.txt
var licenses string

func env(name, fallback string) string {
	if v := os.Getenv(name); v != "" {
		return v
	}
	return fallback
}

func main() {
	if len(os.Args) > 1 && os.Args[1] == "licenses" {
		fmt.Print(licenses)
		return
	}
	mbit, err := strconv.ParseFloat(env("AKEBONO_RELAY_MBIT", "200"), 64)
	if err != nil || mbit <= 0 {
		log.Fatal("AKEBONO_RELAY_MBIT must be a positive number")
	}
	// Whoever knows it can use this relay; it opens no device. The app gives each connection a name and password made from it.
	secret, err := os.ReadFile(os.Getenv("AKEBONO_RELAY_SECRET_FILE"))
	if err != nil || len(strings.TrimSpace(string(secret))) < 16 {
		log.Fatal("AKEBONO_RELAY_SECRET_FILE must name a readable file with a secret of at least 16 characters")
	}
	address := env("AKEBONO_RELAY_LISTEN", ":3478")
	relay, err := startRelay(relayConfig{
		TCP: address,
		UDP: env("AKEBONO_RELAY_LISTEN_UDP", address),
		// For everyone together, so that the relay never takes the whole line.
		Rate:   mbit * 1e6 / 8,
		Secret: []byte(strings.TrimSpace(string(secret))),
	})
	if err != nil {
		log.Fatal(err)
	}
	defer relay.Close()
	log.Printf("akebono-relay listening on %s", address)
	select {}
}
