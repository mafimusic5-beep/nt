#!/system/bin/sh

case "$1" in
  tcp) set -- "$2" "$3" ;;
  udp) set -- "$2" "$3" -u ;;
  ipv6)
    (printf '%s' "$2"; sleep 1) | timeout 5 nc -w 3 "$4" "$3"
    exit $?
    ;;
  dns)
    (printf '%s' "$2"; sleep 1) | timeout 9 nc -w 4 "$2.skryon-qa.test" "$3" 2>&1
    exit $?
    ;;
  *) exit 2 ;;
esac

marker=$1
port=$2
shift 2
# Keep stdin open long enough for netcat to receive the fixture's reply.
(printf '%s' "$marker"; sleep 1) | timeout 5 nc "$@" -w 3 10.0.2.2 "$port"
