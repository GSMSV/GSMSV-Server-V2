// 새 보안 알림(Code scanning·Dependabot·Secret scanning 경보, Security Advisory)을 모아 Discord로 보낸다.
// 저장소 웹훅을 Discord의 `/github` 주소로 보내면 Discord가 보안 이벤트를 버리고, `/github`를 빼면 형식이 달라 거절한다.
// 그래서 정기 실행으로 API를 읽어 Discord 형식(embed)으로 바꿔 보낸다.
//
// 환경 변수
// - GITHUB_REPOSITORY: owner/repo
// - SECURITY_ALERT_TOKEN: 경보·Advisory를 읽는 토큰 (fine-grained, 읽기 전용)
// - ACTIONS_TOKEN: 이 workflow의 직전 실행을 읽는 토큰 (기본 GITHUB_TOKEN)
// - DISCORD_WEBHOOK_URL: Discord 일반 웹훅 주소 (`/github`를 붙이지 않는다)
// - SINCE_HOURS: 값이 있으면 직전 실행 대신 지금부터 이 시간 전까지를 본다 (수동 실행용)
// - DRY_RUN: `true`면 보내지 않고 보낼 내용을 출력한다
import { appendFileSync } from 'node:fs'

const API = 'https://api.github.com'
const WORKFLOW_FILE = 'security-notify.yml'
const DEFAULT_WINDOW_MS = 30 * 60 * 1000
const EMBEDS_PER_MESSAGE = 10
const MAX_RETRIES = 5

const repo = required('GITHUB_REPOSITORY')
const alertToken = required('SECURITY_ALERT_TOKEN')
const actionsToken = process.env.ACTIONS_TOKEN || alertToken
const dryRun = process.env.DRY_RUN === 'true'
// 알림을 받을 Discord 역할 ID. 숫자가 아니면 멘션하지 않는다
const roleId = /^\d+$/.test(process.env.DISCORD_ROLE_ID ?? '') ? process.env.DISCORD_ROLE_ID : ''
const webhookUrl = dryRun ? process.env.DISCORD_WEBHOOK_URL : required('DISCORD_WEBHOOK_URL')

const SEVERITY = {
  critical: { label: '치명', color: 0x8b0000, rank: 0 },
  high: { label: '높음', color: 0xd73a49, rank: 1 },
  medium: { label: '보통', color: 0xfb8500, rank: 2 },
  moderate: { label: '보통', color: 0xfb8500, rank: 2 },
  low: { label: '낮음', color: 0xf2c744, rank: 3 },
}
const UNKNOWN_SEVERITY = { label: '미정', color: 0x6e7781, rank: 4 }

const ADVISORY_STATE = {
  triage: '제보 (검토 전)',
  draft: '초안',
  published: '공개',
  closed: '닫힘',
  withdrawn: '철회',
}

function required(name) {
  const value = process.env[name]
  if (!value) {
    console.error(`환경 변수 ${name}이(가) 없다`)
    process.exit(1)
  }
  return value
}

function severityOf(value) {
  return SEVERITY[String(value ?? '').toLowerCase()] ?? UNKNOWN_SEVERITY
}

function truncate(text, max) {
  const s = String(text ?? '')
  return s.length > max ? `${s.slice(0, max - 1)}…` : s
}

async function github(path, token) {
  const res = await fetch(path.startsWith('http') ? path : `${API}${path}`, {
    headers: {
      Accept: 'application/vnd.github+json',
      Authorization: `Bearer ${token}`,
      'X-GitHub-Api-Version': '2022-11-28',
      'User-Agent': 'security-notify',
    },
  })
  if (!res.ok) {
    const body = await res.text()
    const error = new Error(`GitHub API ${res.status}: ${path} ${truncate(body, 300)}`)
    error.status = res.status
    throw error
  }
  return { data: await res.json(), next: /<([^>]+)>;\s*rel="next"/.exec(res.headers.get('link') ?? '')?.[1] }
}

// 최신순으로 받다가 기준 시각보다 오래된 항목이 나오면 멈춘다
async function listSince(path, since, timeField) {
  const items = []
  let url = path
  while (url) {
    const { data, next } = await github(url, alertToken)
    for (const item of data) {
      if (new Date(item[timeField]) < since) return items
      items.push(item)
    }
    url = next
  }
  return items
}

async function resolveSince() {
  const hours = Number(process.env.SINCE_HOURS)
  if (hours > 0) return new Date(Date.now() - hours * 3600 * 1000)
  // 수동 실행은 기간을 따로 정하므로 스케줄 실행만 기준으로 삼는다
  try {
    const { data } = await github(
      `/repos/${repo}/actions/workflows/${WORKFLOW_FILE}/runs?event=schedule&status=success&per_page=1`,
      actionsToken,
    )
    const started = data.workflow_runs?.[0]?.run_started_at
    if (started) return new Date(started)
  } catch (error) {
    if (error.status !== 404) throw error
  }
  return new Date(Date.now() - DEFAULT_WINDOW_MS)
}

function codeScanningEmbed(alert) {
  const level = alert.rule?.security_severity_level ?? alert.rule?.severity
  const severity = severityOf(level)
  return {
    rank: severity.rank,
    embed: {
      title: truncate(`[코드 스캔] ${alert.rule?.id ?? '규칙 없음'}`, 256),
      url: alert.html_url,
      color: severity.color,
      description: truncate(alert.rule?.description ?? alert.most_recent_instance?.message?.text ?? '', 1000),
      fields: [
        { name: '심각도', value: severity.label, inline: true },
        { name: '도구', value: alert.tool?.name ?? '알 수 없음', inline: true },
        { name: '위치', value: truncate(alert.most_recent_instance?.location?.path ?? '없음', 200), inline: true },
      ],
      timestamp: alert.created_at,
    },
  }
}

function dependabotEmbed(alert) {
  const advisory = alert.security_advisory ?? {}
  const severity = severityOf(advisory.severity)
  const pkg = alert.dependency?.package ?? {}
  const patched = alert.security_vulnerability?.first_patched_version?.identifier
  return {
    rank: severity.rank,
    embed: {
      title: truncate(`[Dependabot] ${pkg.name ?? '패키지 없음'}`, 256),
      url: alert.html_url,
      color: severity.color,
      description: truncate(advisory.summary ?? '', 1000),
      fields: [
        { name: '심각도', value: severity.label, inline: true },
        { name: 'CVE', value: advisory.cve_id ?? advisory.ghsa_id ?? '없음', inline: true },
        { name: '수정 버전', value: patched ?? '없음', inline: true },
      ],
      timestamp: alert.created_at,
    },
  }
}

// 비밀값(`secret`)은 절대 넣지 않는다. 종류와 링크만 보낸다
function secretScanningEmbed(alert) {
  return {
    rank: SEVERITY.critical.rank,
    embed: {
      title: truncate(`[비밀값 노출] ${alert.secret_type_display_name ?? alert.secret_type ?? '종류 없음'}`, 256),
      url: alert.html_url,
      color: SEVERITY.critical.color,
      description: '저장소에서 비밀값이 발견됐다. 커밋을 지우는 것으로 끝내지 말고 값을 교체해야 한다.',
      timestamp: alert.created_at,
    },
  }
}

// 본문의 `### Summary` 부분만 꺼낸다. 재현 방법이 들어 있는 나머지 본문은 채널에 올리지 않는다
function advisorySummary(description) {
  const match = /^#{1,6}\s*Summary\s*\r?\n([\s\S]*?)(?=^#{1,6}\s|(?![\s\S]))/im.exec(description ?? '')
  return match ? match[1].trim() : ''
}

function advisoryEmbed(advisory, since) {
  const severity = severityOf(advisory.severity)
  const created = new Date(advisory.created_at) >= since
  const published = advisory.published_at && new Date(advisory.published_at) >= since
  const change = created ? '새 Advisory' : published ? 'Advisory 공개' : 'Advisory 변경'
  const cvss = advisory.cvss_severities?.cvss_v3 ?? advisory.cvss
  const people = [
    ...(advisory.collaborating_users ?? []).map((u) => u.login),
    ...(advisory.collaborating_teams ?? []).map((t) => `팀 ${t.slug}`),
  ]
  const versions = (advisory.vulnerabilities ?? [])
    .map((v) => [v.vulnerable_version_range, v.patched_versions && `수정: ${v.patched_versions}`].filter(Boolean).join(' / '))
    .filter(Boolean)
  return {
    rank: severity.rank,
    embed: {
      title: truncate(`[${change}] ${advisory.summary ?? advisory.ghsa_id}`, 256),
      url: advisory.html_url,
      color: severity.color,
      description: truncate(advisorySummary(advisory.description), 1500),
      fields: [
        { name: '상태', value: ADVISORY_STATE[advisory.state] ?? advisory.state, inline: true },
        { name: 'ID', value: advisory.ghsa_id, inline: true },
        { name: '심각도', value: cvss?.score ? `${severity.label} (CVSS ${cvss.score})` : severity.label, inline: true },
        { name: 'CWE', value: (advisory.cwes ?? []).map((c) => c.cwe_id).join(', ') || '없음', inline: true },
        { name: '담당자', value: people.length ? people.join(', ') : '없음', inline: true },
        { name: '영향 버전', value: truncate(versions.join('\n') || '없음', 1024) },
      ],
      timestamp: advisory.updated_at,
    },
  }
}

async function collect(since) {
  const results = []
  const errors = []
  const sources = [
    ['Code scanning', `/repos/${repo}/code-scanning/alerts?state=open&sort=created&direction=desc&per_page=100`, 'created_at', codeScanningEmbed],
    ['Dependabot', `/repos/${repo}/dependabot/alerts?state=open&sort=created&direction=desc&per_page=100`, 'created_at', dependabotEmbed],
    ['Secret scanning', `/repos/${repo}/secret-scanning/alerts?state=open&sort=created&direction=desc&per_page=100`, 'created_at', secretScanningEmbed],
    ['Security Advisory', `/repos/${repo}/security-advisories?sort=updated&direction=desc&per_page=100`, 'updated_at', (a) => advisoryEmbed(a, since)],
  ]
  for (const [name, path, timeField, toEmbed] of sources) {
    try {
      const items = await listSince(path, since, timeField)
      results.push(...items.map(toEmbed))
      console.log(`${name}: ${items.length}건`)
    } catch (error) {
      errors.push(`${name}: ${error.message}`)
    }
  }
  results.sort((a, b) => a.rank - b.rank)
  return { embeds: results.map((r) => r.embed), errors }
}

async function sendToDiscord(payload) {
  const url = `${webhookUrl}${webhookUrl.includes('?') ? '&' : '?'}wait=true`
  for (let attempt = 0; attempt <= MAX_RETRIES; attempt++) {
    const res = await fetch(url, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify(payload),
    })
    if (res.ok) return
    if (res.status === 429) {
      const body = await res.json().catch(() => ({}))
      const waitMs = Math.ceil((Number(body.retry_after) || 1) * 1000)
      await new Promise((resolve) => setTimeout(resolve, waitMs))
      continue
    }
    // 응답에 웹훅 주소가 섞이지 않도록 상태 코드와 본문 일부만 남긴다
    throw new Error(`Discord ${res.status}: ${truncate(await res.text(), 300)}`)
  }
  throw new Error('Discord 429가 계속돼 보내지 못했다')
}

function writeSummary(lines) {
  const path = process.env.GITHUB_STEP_SUMMARY
  if (path) appendFileSync(path, `${lines.join('\n')}\n`)
}

const since = await resolveSince()
console.log(`기준 시각: ${since.toISOString()}`)
const { embeds, errors } = await collect(since)

if (embeds.length) {
  const total = embeds.length
  for (let i = 0; i < total; i += EMBEDS_PER_MESSAGE) {
    const payload = {
      // 멘션은 첫 메시지에만 붙이고, 그 역할 말고는 아무도 멘션하지 않는다
      content: i === 0 ? [roleId && `<@&${roleId}>`, `\`${repo}\``].filter(Boolean).join(' ') : undefined,
      embeds: embeds.slice(i, i + EMBEDS_PER_MESSAGE),
      allowed_mentions: { parse: [], roles: i === 0 && roleId ? [roleId] : [] },
    }
    if (dryRun) console.log(JSON.stringify(payload, null, 2))
    else await sendToDiscord(payload)
  }
}

writeSummary([
  `기준 시각: \`${since.toISOString()}\``,
  `보낸 알림: ${embeds.length}건${dryRun ? ' (DRY_RUN, 보내지 않음)' : ''}`,
  ...errors.map((e) => `- 실패: ${e}`),
])
console.log(`보낸 알림: ${embeds.length}건${dryRun ? ' (DRY_RUN)' : ''}`)

if (errors.length) {
  for (const e of errors) console.error(e)
  process.exit(1)
}
