#!/bin/bash
# Restarts the test server on this machine, relay included, for an emulator and browsers here. Run it with bash; $R as in tools/desktop.
ip=$(ip -4 route get 1.1.1.1 | grep -oP 'src \K\S+')
pkill -x akebono; while pgrep -x akebono >/dev/null; do sleep .05; done
AKEBONO_RELAY_IP=$ip AKEBONO_TURN_TCP=$ip:5349 AKEBONO_HTTP=127.0.0.1:8080 AKEBONO_RELAY_URL="turn:$ip:5349?transport=tcp" \
  setsid nohup "$R/akebono" >> "$R/server.log" 2>&1 < /dev/null &
for _ in $(seq 40); do curl -s -o /dev/null http://127.0.0.1:8080/healthz && exit; sleep .1; done; exit 1
