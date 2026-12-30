#!/usr/bin/env bash
# 사용법: pull-deploy.sh [--force]
# 서버의 systemd timer가 주기적으로 부른다. 채널 태그가 가리키는 이미지가 바뀌었으면 출처를 검증한 뒤 교체하고,
# 상태 확인에 실패하면 이전 이미지로 되돌린다. --force는 이미지가 그대로여도 다시 띄운다 (환경 파일을 고쳤을 때)
#
# 이 스크립트는 root로 돌기 때문에 서버에 고정해 두고, 이미지나 저장소에서 자동으로 갱신하지 않는다
set -euo pipefail

CONFIG_DIR="${CONFIG_DIR:-/etc/gsmsv}"
STATE_DIR="${STATE_DIR:-/var/lib/gsmsv-deploy}"
LOCK_FILE="${LOCK_FILE:-/run/gsmsv-deploy.lock}"
HEALTH_ATTEMPTS="${HEALTH_ATTEMPTS:-30}"
HEALTH_INTERVAL="${HEALTH_INTERVAL:-2}"

REPO="GSMSV/GSMSV-Server-V2"
SIGNER_WORKFLOW="${REPO}/.github/workflows/ci.yml"
IMAGE_REPO="ghcr.io/gsmsv/gsmsv-server-v2"
ENV_FILE="${CONFIG_DIR}/app.env"

FORCE=false
case "${1:-}" in
  '') ;;
  --force) FORCE=true ;;
  *) echo "알 수 없는 인자: $1" >&2; exit 2 ;;
esac

read_file() {
  if [ -f "$1" ]; then tr -d '[:space:]' < "$1"; fi
}

is_digest() {
  [[ "$1" =~ ^sha256:[0-9a-f]{64}$ ]]
}

# compose <이미지 digest> <compose 파일> <명령...>
compose() {
  local digest="$1" file="$2"
  shift 2
  APP_IMAGE="${IMAGE_REPO}@${digest}" docker compose -p gsmsv -f "$file" --env-file "$ENV_FILE" "$@"
}

# health_check <이미지 digest> <compose 파일>
health_check() {
  local port body
  port="$(compose "$1" "$2" port app 8080 | cut -d: -f2)" || return 1
  for _ in $(seq 1 "$HEALTH_ATTEMPTS"); do
    # 응답이 없는 컨테이너를 계속 기다리면 되돌리기 전에 systemd가 스크립트를 끝낸다
    body="$(curl -fsS --max-time 5 "http://localhost:${port}/actuator/health")" || body=''
    if [[ "$body" == *'"status":"UP"'* ]]; then
      return 0
    fi
    sleep "$HEALTH_INTERVAL"
  done
  return 1
}

# 지금 떠 있는 app 컨테이너의 digest. 이 방식으로 처음 배포할 때 되돌릴 대상을 찾는 데 쓴다
running_digest() {
  local container image
  container="$(docker ps -q --filter label=com.docker.compose.project=gsmsv --filter label=com.docker.compose.service=app | head -n 1)"
  [ -n "$container" ] || return 0
  image="$(docker inspect --format '{{.Image}}' "$container")"
  docker image inspect --format '{{range .RepoDigests}}{{println .}}{{end}}' "$image" \
    | sed -n "s|^${IMAGE_REPO}@||p" | head -n 1
}

# 새 이미지와 직전 이미지만 남긴다
cleanup_images() {
  local digest
  docker image ls "$IMAGE_REPO" --digests --format '{{.Digest}}' | sort -u | while read -r digest; do
    if is_digest "$digest" && [ "$digest" != "$TARGET" ] && [ "$digest" != "$PREV" ]; then
      docker image rm "${IMAGE_REPO}@${digest}" || true
    fi
  done
  docker image prune -f
}

exec 9> "$LOCK_FILE"
if ! flock -n 9; then
  echo "다른 배포가 진행 중이다"
  exit 0
fi

# 서버마다 받을 브랜치를 정한다. 운영은 main, 개발은 develop
CHANNEL="$(read_file "${CONFIG_DIR}/channel")"
case "$CHANNEL" in
  main | develop) ;;
  *) echo "${CONFIG_DIR}/channel은 main 또는 develop이어야 한다" >&2; exit 1 ;;
esac

WORK_DIR="$(mktemp -d)"
trap 'rm -rf "$WORK_DIR"' EXIT
mkdir -p "$STATE_DIR"

# 로그인 정보는 실행하는 동안만 임시 디렉터리에 둔다
GH_TOKEN="$(read_file "${CONFIG_DIR}/ghcr-token")"
export GH_TOKEN
export DOCKER_CONFIG="${WORK_DIR}/docker"
mkdir -p "$DOCKER_CONFIG"
printf '%s' "$GH_TOKEN" | docker login ghcr.io -u gsmsv --password-stdin > /dev/null 2>&1 \
  || { echo "GHCR 로그인 실패" >&2; exit 1; }

# pin 파일이 있으면 채널 대신 그 digest를 쓴다 (수동 되돌리기)
PIN="$(read_file "${CONFIG_DIR}/pin")"
if [ -n "$PIN" ]; then
  TARGET="$PIN"
else
  # {{.Manifest로 시작하는 형식은 buildx 0.33.0 전에는 무시되고 전체 정보가 나온다
  TARGET="$(docker buildx imagetools inspect "${IMAGE_REPO}:${CHANNEL}" --format '{{printf "%s" .Manifest.Digest}}')"
fi
is_digest "$TARGET" || { echo "이미지 digest 형식이 아니다: ${TARGET}" >&2; exit 1; }

CURRENT="$(read_file "${STATE_DIR}/current")"
if [ "$FORCE" = false ]; then
  [ "$TARGET" != "$CURRENT" ] || exit 0
  # 이미 실패해 되돌린 이미지는 다시 시도하지 않는다. 다음 이미지가 올라오거나 --force면 다시 배포한다
  [ "$TARGET" != "$(read_file "${STATE_DIR}/failed")" ] || exit 0
fi

# 채널 브랜치에서 CI workflow가 GitHub 호스팅 runner로 만든 이미지만 받는다. 통과하기 전에는 내려받지 않는다
if ! gh attestation verify "oci://${IMAGE_REPO}@${TARGET}" \
  --repo "$REPO" \
  --signer-workflow "$SIGNER_WORKFLOW" \
  --source-ref "refs/heads/${CHANNEL}" \
  --deny-self-hosted-runners \
  --format json --jq '.[0].verificationResult.signature.certificate.sourceRepositoryDigest' \
  > "${WORK_DIR}/commit" 2> "${WORK_DIR}/verify.log"; then
  cat "${WORK_DIR}/verify.log" >&2
  echo "attestation 검증 실패. 배포하지 않는다: ${TARGET}" >&2
  exit 1
fi
COMMIT="$(read_file "${WORK_DIR}/commit")"
[[ "$COMMIT" =~ ^[0-9a-f]{40}$ ]] || { echo "attestation에서 커밋을 읽지 못했다" >&2; exit 1; }

# 옛 이미지에도 올바른 출처 증명이 있다. 채널 태그를 옛 이미지로 옮겨 서버를 내리지 못하게
# 채널에서 마지막으로 배포한 커밋과 같거나 그 뒤의 커밋만 받는다. 일부러 내릴 때는 pin을 쓴다
LAST_COMMIT="$(read_file "${STATE_DIR}/commit")"
if [ -z "$PIN" ] && [ -n "$LAST_COMMIT" ] && [ "$COMMIT" != "$LAST_COMMIT" ]; then
  RELATION="$(gh api "repos/${REPO}/compare/${LAST_COMMIT}...${COMMIT}" --jq .status)" \
    || { echo "커밋 순서를 확인하지 못했다. 다음 주기에 다시 시도한다" >&2; exit 1; }
  if [ "$RELATION" != ahead ]; then
    echo "마지막으로 배포한 커밋보다 새롭지 않아 배포하지 않는다: ${COMMIT} (${RELATION})" >&2
    exit 1
  fi
fi
echo "attestation 검증 통과 → digest pull: ${TARGET}"
docker pull -q "${IMAGE_REPO}@${TARGET}"

# compose 파일도 검증한 이미지에서 꺼낸다. 저장소에서 따로 받으면 검증하지 않은 파일이 섞인다
NEW_COMPOSE="${WORK_DIR}/compose.yml"
container="$(docker create "${IMAGE_REPO}@${TARGET}")"
docker cp "${container}:/app/deploy/compose.yml" "$NEW_COMPOSE" || { docker rm "$container" > /dev/null; exit 1; }
docker rm "$container" > /dev/null

# 환경 변수가 빠졌으면 떠 있는 서비스를 건드리기 전에 멈춘다. 환경 파일을 채우면 다음 주기에 다시 시도한다
compose "$TARGET" "$NEW_COMPOSE" config -q

PREV="$CURRENT"
PREV_COMPOSE="${STATE_DIR}/compose.yml"
if [ -z "$PREV" ]; then
  PREV="$(running_digest)"
fi
[ -f "$PREV_COMPOSE" ] || PREV_COMPOSE="$NEW_COMPOSE"
echo "이전: ${PREV:-없음} → 새 이미지: ${TARGET}"

if [ -n "$PIN" ]; then
  # 옛 이미지에는 그 뒤에 적용된 마이그레이션 파일이 없어 Flyway 검증에 실패한다 (#281)
  export SPRING_FLYWAY_IGNOREMIGRATIONPATTERNS='*:missing,*:future'
fi

if compose "$TARGET" "$NEW_COMPOSE" up -d && health_check "$TARGET" "$NEW_COMPOSE"; then
  cp "$NEW_COMPOSE" "${STATE_DIR}/compose.yml"
  if [ "$PREV" != "$TARGET" ]; then echo "$PREV" > "${STATE_DIR}/previous"; fi
  echo "$TARGET" > "${STATE_DIR}/current"
  # pin으로 내린 커밋을 기준으로 삼으면 pin을 지운 뒤 옛 이미지를 받을 수 있어 채널 배포만 기록한다
  if [ -z "$PIN" ]; then echo "$COMMIT" > "${STATE_DIR}/commit"; fi
  rm -f "${STATE_DIR}/failed"
  # 정리에 실패해도 배포 결과는 성공으로 둔다
  cleanup_images || echo "이미지 정리 실패 (배포는 성공)"
  echo "배포 성공: ${TARGET}"
  exit 0
fi

echo "상태 확인 실패: ${TARGET}" >&2
echo "$TARGET" > "${STATE_DIR}/failed"
compose "$TARGET" "$NEW_COMPOSE" logs --tail 50 app || true

if [ -n "$PREV" ] && [ "$PREV" != "$TARGET" ]; then
  echo "이전 이미지로 되돌린다: ${PREV}"
  # 새 이미지가 기동에 실패해도 Flyway 마이그레이션은 이미 적용됐을 수 있다 (#281)
  export SPRING_FLYWAY_IGNOREMIGRATIONPATTERNS='*:missing,*:future'
  if compose "$PREV" "$PREV_COMPOSE" up -d app && health_check "$PREV" "$PREV_COMPOSE"; then
    echo "되돌리기 성공"
  else
    echo "되돌리기도 실패. 직접 확인 필요" >&2
    compose "$PREV" "$PREV_COMPOSE" logs --tail 50 app || true
  fi
fi
exit 1
