#!/usr/bin/env bash
# Run as the Docker-enabled service user in a dedicated deployment directory.
set -euo pipefail
cd "$(dirname "$0")"
umask 077
db=rundock-022-mysql
port=13322
java=${JAVA_HOME:+$JAVA_HOME/bin/}java
if [[ -x dist/usr/lib/jvm/java-21-openjdk-amd64/bin/java ]]; then
  java=$PWD/dist/usr/lib/jvm/java-21-openjdk-amd64/bin/java
fi

init() {
  mkdir secrets
  local first second password
  first=$(openssl rand -hex 32)
  second=$(openssl rand -hex 32)
  password=$(openssl rand -hex 32)
  printf 'MYSQL_ROOT_PASSWORD=%s\nMYSQL_DATABASE=rundock\nMYSQL_USER=rundock\nMYSQL_PASSWORD=%s\n' \
    "$(openssl rand -hex 32)" "$password" >secrets/db.env
  printf 'RUNDOCK_DB_PASSWORD=%s\nRUNDOCK_CLIENTS=pi:%s,peer:%s\n' "$password" "$first" "$second" >secrets/server.env
  printf 'RUNDOCK_TOKEN=%s\n' "$first" >secrets/pi.env
  printf 'RUNDOCK_PEER_TOKEN=%s\n' "$second" >secrets/peer.env
}

database() {
  if docker container inspect "$db" >/dev/null 2>&1; then
    [[ $(docker inspect -f '{{index .Config.Labels "rundock.node"}}' "$db") == "$PWD" ]] || exit 1
    docker start "$db" >/dev/null
  else
    docker run -d --pull=never --name "$db" --label "rundock.node=$PWD" \
      -p "127.0.0.1:$port:3306" --env-file secrets/db.env -v rundock-022-data:/var/lib/mysql \
      mysql:8.0 --innodb-buffer-pool-size=64M >/dev/null
  fi
  for i in {1..60}; do
    if docker exec "$db" sh -c 'MYSQL_PWD="$MYSQL_PASSWORD" mysql -h127.0.0.1 -urundock rundock -e "SELECT 1"' >/dev/null 2>&1; then return; fi
    sleep 1
  done
  echo 'MySQL unavailable' >&2
  exit 1
}

start() {
  [[ -s rundock.jar && -s order_hidden.py && -s secrets/server.env ]]
  "$java" -version
  docker image inspect python:3.12-alpine rundock-project:1 >/dev/null
  database
  (
    flock -n 9 || { echo 'Controller already active' >&2; exit 1; }
    set -a
    source secrets/server.env
    set +a
    export RUNDOCK_DB_URL="jdbc:mysql://127.0.0.1:$port/rundock?sslMode=REQUIRED&connectTimeout=3000&socketTimeout=5000"
    export RUNDOCK_DB_USER=rundock
    nohup "$java" -Xmx256m -jar "$PWD/rundock.jar" --spring.profiles.active=node \
      --server.address=127.0.0.1 --server.port=18080 </dev/null >>node.log 2>&1 &
    echo $! >node.pid
  ) 9>node.lock
}

stop() {
  [[ -f node.pid ]] || return 0
  local pid
  read -r pid <node.pid
  [[ $pid =~ ^[0-9]+$ ]] || exit 1
  if [[ -d /proc/$pid ]]; then
    grep -Fxzq "$PWD/rundock.jar" "/proc/$pid/cmdline" || { echo 'Process identity changed' >&2; exit 1; }
    kill -TERM "$pid"
    flock -w 45 node.lock true
  fi
  rm -f node.pid
}

case "${1:-}" in
  init) init ;;
  start) start ;;
  stop) stop ;;
  restart) stop; start ;;
  *) echo 'Usage: bash node.sh init|start|stop|restart' >&2; exit 2 ;;
esac
