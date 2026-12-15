#!/system/bin/sh

case "$1" in
  tcp) set -- "$2" "$3" ;;
  udp) set -- "$2" "$3" -u ;;
  *) exit 2 ;;
esac

marker=$1
port=$2
shift 2
# Keep stdin open long enough for netcat to receive the fixture's reply.
(printf '%s' "$marker"; sleep 1) | timeout 5 nc "$@" -w 3 10.0.2.2 "$port"
