// docker·gh·curl·flock을 가짜 명령으로 바꿔 pull-deploy.sh의 판단만 검사한다
import assert from 'node:assert/strict'
import { spawnSync } from 'node:child_process'
import { chmodSync, existsSync, mkdirSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { afterEach, beforeEach, test } from 'node:test'
import { fileURLToPath } from 'node:url'

const SCRIPT = fileURLToPath(new URL('../pull-deploy.sh', import.meta.url)).replaceAll('\\', '/')
const digest = (c) => `sha256:${c.repeat(64)}`
const OLD = digest('a')
const NEW = digest('b')
const OLD_COMMIT = '1'.repeat(40)
const NEW_COMMIT = '2'.repeat(40)
const REPO = 'ghcr.io/gsmsv/gsmsv-server-v2'

const DOCKER = `#!/usr/bin/env bash
echo "docker $* APP_IMAGE=\${APP_IMAGE:-} FLYWAY=\${SPRING_FLYWAY_IGNOREMIGRATIONPATTERNS:-}" >> "$FAKE/calls"
case "$*" in
  "login "*) cat > /dev/null ;;
  # 0.33.0 전의 buildx처럼 {{.Manifest로 시작하는 형식은 무시하고 전체 정보를 낸다
  "buildx imagetools inspect"*"--format {{.Manifest"*) printf 'Name: x\\nDigest: %s\\n' "$CHANNEL_DIGEST" ;;
  "buildx imagetools inspect"*) echo "$CHANNEL_DIGEST" ;;
  "ps "*) [ -z "\${RUNNING:-}" ] || echo running ;;
  "inspect "*) echo image-id ;;
  "image inspect "*) echo "${REPO}@$RUNNING" ;;
  "create "*) echo created ;;
  "cp "*) echo "new" > "\${@: -1}" ;;
  "compose "*" config -q") exit "\${CONFIG_EXIT:-0}" ;;
  "compose "*" up -d"*) echo "$APP_IMAGE" > "$FAKE/up"; [ "$APP_IMAGE" != "\${UP_FAILS:-}" ] ;;
  "compose "*" port app 8080") echo "0.0.0.0:1" ;;
esac
`
const CURL = `#!/usr/bin/env bash
echo "curl $*" >> "$FAKE/calls"
[ "$(cat "$FAKE/up")" != "\${UNHEALTHY:-}" ] && echo '{"status":"UP"}'
`
const GH = `#!/usr/bin/env bash
echo "gh $*" >> "$FAKE/calls"
case "$1" in
  api) echo "\${RELATION:-ahead}"; exit "\${COMPARE_EXIT:-0}" ;;
esac
echo "$COMMIT"
exit "\${VERIFY_EXIT:-0}"
`

let dir
beforeEach(() => {
  dir = mkdtempSync(join(tmpdir(), 'pull-deploy-'))
  for (const d of ['bin', 'config', 'state']) mkdirSync(join(dir, d))
  const commands = { docker: DOCKER, curl: CURL, gh: GH, flock: '#!/usr/bin/env bash\nexit "${FLOCK_EXIT:-0}"\n' }
  for (const [name, body] of Object.entries(commands)) {
    writeFileSync(join(dir, 'bin', name), body)
    chmodSync(join(dir, 'bin', name), 0o755)
  }
  write('config/channel', 'main\n')
  write('config/ghcr-token', 'token\n')
  write('config/app.env', '')
  write('calls', '')
})
afterEach(() => rmSync(dir, { recursive: true, force: true }))

const write = (path, body) => writeFileSync(join(dir, path), body)
const read = (path) => (existsSync(join(dir, path)) ? readFileSync(join(dir, path), 'utf8').trim() : undefined)

function run(env = {}, args = []) {
  const root = dir.replaceAll('\\', '/')
  // Windows(Git Bash)에서도 가짜 명령이 먼저 잡히도록 PATH는 bash 안에서 붙인다
  const result = spawnSync('bash', ['-c', 'PATH="$(cd "$FAKE/bin" && pwd):$PATH"; exec bash "$0" "$@"', SCRIPT, ...args], {
    encoding: 'utf8',
    env: {
      ...process.env,
      FAKE: root,
      CONFIG_DIR: `${root}/config`,
      STATE_DIR: `${root}/state`,
      LOCK_FILE: `${root}/lock`,
      HEALTH_ATTEMPTS: '1',
      HEALTH_INTERVAL: '0',
      CHANNEL_DIGEST: NEW,
      COMMIT: NEW_COMMIT,
      ...env,
    },
  })
  return { ...result, calls: read('calls') }
}

test('새 이미지면 검증한 뒤 digest로 받아 띄운다', () => {
  write('state/current', OLD)
  const r = run()
  assert.equal(r.status, 0, r.stderr)
  assert.match(r.stdout, /attestation 검증 통과 → digest pull/)
  assert.equal(read('up'), `${REPO}@${NEW}`)
  assert.equal(read('state/current'), NEW)
  assert.equal(read('state/previous'), OLD)
  assert.ok(r.calls.indexOf('gh attestation verify') < r.calls.indexOf('docker pull'))
})

test('검증할 때 저장소·workflow·브랜치·호스팅 runner를 모두 확인한다', () => {
  write('config/channel', 'develop')
  const verify = run().calls.split('\n').find((l) => l.startsWith('gh '))
  assert.match(verify, /--repo GSMSV\/GSMSV-Server-V2 /)
  assert.match(verify, /--signer-workflow GSMSV\/GSMSV-Server-V2\/\.github\/workflows\/ci\.yml/)
  assert.match(verify, /--source-ref refs\/heads\/develop/)
  assert.match(verify, /--deny-self-hosted-runners/)
})

test('검증에 실패하면 받지도 띄우지도 않는다', () => {
  write('state/current', OLD)
  const r = run({ VERIFY_EXIT: '1' })
  assert.equal(r.status, 1)
  assert.doesNotMatch(r.calls, /docker (pull|create|compose)/)
  assert.equal(read('state/current'), OLD)
})

test('이미지가 그대로면 아무것도 하지 않고, --force면 다시 띄운다', () => {
  write('state/current', NEW)
  assert.equal(run().status, 0)
  assert.equal(read('up'), undefined)
  assert.equal(run({}, ['--force']).status, 0)
  assert.equal(read('up'), `${REPO}@${NEW}`)
})

test('상태 확인에 실패하면 이전 이미지로 되돌리고 같은 이미지를 다시 시도하지 않는다', () => {
  write('state/current', OLD)
  write('state/compose.yml', 'old')
  const r = run({ UNHEALTHY: `${REPO}@${NEW}` })
  assert.equal(r.status, 1)
  assert.match(r.stdout, /되돌리기 성공/)
  // 응답이 없는 컨테이너에서 멈추지 않으려면 요청마다 시간 제한이 있어야 한다
  for (const line of r.calls.split('\n').filter((l) => l.startsWith('curl '))) assert.match(line, /--max-time \d+/)
  assert.equal(read('up'), `${REPO}@${OLD}`)
  assert.equal(read('state/current'), OLD)
  assert.equal(read('state/compose.yml'), 'old')
  assert.match(r.calls, /state\/compose\.yml .*up -d app .*FLYWAY=\*:missing,\*:future/)
  write('calls', '')
  const again = run()
  assert.equal(again.status, 0)
  assert.doesNotMatch(again.calls, /docker pull/)
})

test('컨테이너를 띄우는 명령이 실패해도 되돌린다', () => {
  write('state/current', OLD)
  assert.equal(run({ UP_FAILS: `${REPO}@${NEW}` }).status, 1)
  assert.equal(read('up'), `${REPO}@${OLD}`)
})

test('첫 배포가 실패하면 떠 있던 컨테이너의 이미지로 되돌린다', () => {
  assert.equal(run({ RUNNING: OLD, UNHEALTHY: `${REPO}@${NEW}` }).status, 1)
  assert.equal(read('up'), `${REPO}@${OLD}`)
})

test('환경 변수가 빠졌으면 떠 있는 서비스를 건드리지 않고 다음에 다시 시도한다', () => {
  write('state/current', OLD)
  assert.notEqual(run({ CONFIG_EXIT: '1' }).status, 0)
  assert.equal(read('up'), undefined)
  assert.equal(read('state/failed'), undefined)
})

test('pin 파일이 있으면 채널 대신 그 digest를 검증해 띄운다', () => {
  write('state/current', NEW)
  write('config/pin', OLD)
  const r = run()
  assert.equal(r.status, 0, r.stderr)
  assert.equal(read('up'), `${REPO}@${OLD}`)
  assert.match(r.calls, new RegExp(`gh attestation verify oci://${REPO}@${OLD}`))
  assert.match(r.calls, /up -d .*FLYWAY=\*:missing,\*:future/)
})

test('마지막으로 배포한 커밋보다 새로운 이미지만 받는다', () => {
  write('state/current', OLD)
  write('state/commit', OLD_COMMIT)
  for (const env of [{ RELATION: 'behind' }, { RELATION: 'diverged' }, { COMPARE_EXIT: '1' }]) {
    write('calls', '')
    const r = run(env, ['--force'])
    assert.equal(r.status, 1)
    assert.doesNotMatch(r.calls, /docker (pull|create|compose)/)
  }
  assert.equal(read('state/commit'), OLD_COMMIT)
  const r = run()
  assert.equal(r.status, 0, r.stderr)
  assert.match(r.calls, new RegExp(`compare/${OLD_COMMIT}\\.\\.\\.${NEW_COMMIT}`))
  assert.equal(read('state/commit'), NEW_COMMIT)
})

test('pin은 옛 커밋도 받지만 채널의 기준 커밋은 바꾸지 않는다', () => {
  write('state/current', NEW)
  write('state/commit', NEW_COMMIT)
  write('config/pin', OLD)
  const r = run({ COMMIT: OLD_COMMIT, RELATION: 'behind' })
  assert.equal(r.status, 0, r.stderr)
  assert.equal(read('state/current'), OLD)
  assert.equal(read('state/commit'), NEW_COMMIT)
})

test('채널이나 digest 형식이 틀리면 멈춘다', () => {
  write('config/pin', 'latest')
  assert.equal(run().status, 1)
  rmSync(join(dir, 'config/pin'))
  write('config/channel', 'feature')
  assert.equal(run().status, 1)
  assert.equal(read('up'), undefined)
})

test('다른 배포가 진행 중이면 아무것도 하지 않는다', () => {
  assert.equal(run({ FLOCK_EXIT: '1' }).status, 0)
  assert.equal(read('calls'), '')
})
