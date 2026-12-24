#!/bin/bash
# serve.sh: restarts, on this machine, the viewer page and a message relay of its own (tools/relay.mjs, port $PORT or 8080) and the
# picture relay (port 3478) for an emulator and browsers here. The page is for this machine only.
PORT=${PORT:-8080}
pkill -f "[t]ools/relay.mjs $PORT"
pkill -x akebono-relay
sleep .2
head -c 18 /dev/urandom | base64 > "$R/relay-secret"
AKEBONO_RELAY_SECRET_FILE=$R/relay-secret setsid nohup "$R/akebono-relay" >> "$R/server.log" 2>&1 < /dev/null &
setsid nohup node tools/relay.mjs $PORT >> "$R/server.log" 2>&1 < /dev/null &
for _ in $(seq 40); do curl -s -o /dev/null http://127.0.0.1:$PORT/ && exit; sleep .1; done; exit 1
