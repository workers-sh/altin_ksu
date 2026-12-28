#!/system/bin/sh
# KernelSU Action button: toggle Altin VPN via localhost HTTP API
printf 'POST /api/toggle HTTP/1.0\r\nHost: 127.0.0.1\r\nContent-Length: 0\r\n\r\n' | toybox nc 127.0.0.1 9099 2>/dev/null | grep -o '"running":[a-z]*'
