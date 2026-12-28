#!/usr/bin/env bash
# SecureHub를 설치하거나 새 버전으로 바꾼다. 이 폴더와 securance-app.jar를 서버에 올린 뒤 실행한다.
#   sudo ./install.sh <securance-app.jar 경로> <버전 이름>
# 기동에 실패하면 이전 버전으로 되돌린다. SecurePro 서비스는 건드리지 않는다.
set -euo pipefail

JAR=${1:?사용법: sudo ./install.sh <jar 경로> <버전 이름>}
VERSION=${2:?버전 이름이 필요합니다}
HERE=$(cd "$(dirname "$0")" && pwd)
ROOT=/opt/securehub
ETC=/etc/securehub

[ "$(id -u)" = 0 ] || { echo "root 권한이 필요합니다."; exit 1; }
[[ "$VERSION" =~ ^[A-Za-z0-9._-]+$ && "$VERSION" != current ]] || { echo "버전 이름이 올바르지 않습니다."; exit 1; }
[ -f "$JAR" ] || { echo "jar가 없습니다: $JAR"; exit 1; }
[ ! -e "$ROOT/$VERSION" ] || { echo "이미 설치된 버전입니다: $VERSION"; exit 1; }
java -version 2>&1 | grep -q 'version "21' || { echo "Java 21이 필요합니다(openjdk-21-jre-headless)."; exit 1; }

id securehub >/dev/null 2>&1 || useradd --system --home-dir /var/lib/securehub --shell /usr/sbin/nologin securehub
install -d -m 0755 "$ROOT" "$ROOT/$VERSION"
install -d -m 0750 -o root -g securehub "$ETC"
install -d -m 0750 -o securehub -g securehub /var/lib/securehub /var/lib/securehub/loc-images /var/log/securehub

# 서버에서 고친 설정을 덮어쓰지 않는다.
[ -f "$ETC/application.yml" ] || install -m 0640 -o root -g securehub "$HERE/application.yml.example" "$ETC/application.yml"
[ -f "$ETC/securehub.env" ] || { echo "$ETC/securehub.env가 없습니다. securehub.env.example을 참고해 먼저 만드세요."; rmdir "$ROOT/$VERSION"; exit 1; }
chown root:securehub "$ETC/securehub.env"
chmod 0640 "$ETC/securehub.env"

# HTTPS를 쓰는 설정이면 인증서를 먼저 확인한다. 없으면 서비스가 뜨지 않는다.
CERT=$(awk '/^server:/{s=1;next} /^[^ #]/{s=0} s&&$1=="certificate:"{sub(/^file:/,"",$2);print $2;exit}' "$ETC/application.yml")
KEY=$(awk '/^server:/{s=1;next} /^[^ #]/{s=0} s&&$1=="certificate-private-key:"{sub(/^file:/,"",$2);print $2;exit}' "$ETC/application.yml")
if [ -n "$CERT" ]; then
  for f in "$CERT" "$KEY"; do
    runuser -u securehub -- test -r "$f" || { echo "securehub 계정이 인증서 파일을 읽을 수 없습니다: $f"; rmdir "$ROOT/$VERSION"; exit 1; }
  done
fi

install -m 0644 "$JAR" "$ROOT/$VERSION/securance-app.jar"
install -m 0644 "$HERE/securehub.service" /etc/systemd/system/securehub.service
systemctl daemon-reload

PORT=$(awk '/^server:/{s=1;next} /^[^ #]/{s=0} s&&$1=="port:"{print $2;exit}' "$ETC/application.yml")
PORT=${PORT:-28045}
# 인증서 검증을 끄지 않고, 설정한 인증서로 뜬 서버인지 확인한다(인증서에 127.0.0.1이 있어야 한다).
if [ -n "$CERT" ]; then
  CHECK_URL="https://127.0.0.1:$PORT/actuator/health"; CURL_TLS=(--cacert "$CERT")
else
  CHECK_URL="http://127.0.0.1:$PORT/actuator/health"; CURL_TLS=()
fi
PREVIOUS=$(readlink "$ROOT/current" || true)

start_and_wait() {
  systemctl restart securehub || return 1
  for _ in $(seq 1 60); do
    sleep 2
    systemctl is-active --quiet securehub || return 1
    # 상태 점검(DB 포함)이 성공하면 준비된 것이다. 로그인 화면은 클라이언트 자리가 다 차면 403이라 쓰지 않는다.
    curl -fsS "${CURL_TLS[@]}" -o /dev/null --max-time 5 "$CHECK_URL" 2>/dev/null && return 0
  done
  return 1
}

ln -sfn "$VERSION" "$ROOT/current"
if start_and_wait; then
  systemctl enable securehub >/dev/null 2>&1
  echo "설치 완료: $VERSION (웹 포트 $PORT)"
  exit 0
fi

echo "기동하지 못했습니다. 로그: journalctl -u securehub"
systemctl stop securehub || true
if [ -n "$PREVIOUS" ]; then
  ln -sfn "$PREVIOUS" "$ROOT/current"
  start_and_wait && echo "이전 버전으로 되돌렸습니다: $PREVIOUS" || echo "이전 버전도 기동하지 못했습니다: $PREVIOUS"
fi
exit 1
