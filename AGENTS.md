# AGENTS.md

GSMSV v2의 Kotlin API 서버(Spring Boot)다. AI 코딩 도구(Claude Code, Codex)는 이 문서를 따른다. 이 저장소의 AI용 규칙은 이 문서 한 곳에만 둔다.

- 사람용 원본 규칙은 [.github/CONTRIBUTING.md](.github/CONTRIBUTING.md)다. 깃 규칙이 충돌하면 CONTRIBUTING이 우선한다
- 저장소끼리 함께 쓰는 약속(API 명세, 권한, 자원 이름)의 원본은 [GSMSV-Contracts-V2](https://github.com/GSMSV/GSMSV-Contracts-V2)(이하 "계약")다. 이 문서는 계약을 다시 쓰지 않고 가리키기만 한다. 이 문서와 계약이 다르면 계약이 맞다
- 커밋·PR·이슈·리뷰 처리 절차는 `.claude/skills/`의 스킬에 있다 (`git-commit`, `write-pr`, `create-issue`, `resolve-reviews`). Codex는 해당 `SKILL.md`를 읽고 그 절차를 따른다
- 커밋·PR·이슈 절차는 `.claude/skills/`의 스킬에 있다 (`git-commit`, `write-pr`, `create-issue`)
- Codex용 하네스는 따로 둔다. 스킬은 `.agents/skills/`에 같은 내용의 사본이 있고, hook은 `.codex/hooks.json`이 `.claude/hooks/`의 스크립트를 그대로 부른다
  - `.claude/skills/`를 고치면 `.agents/skills/`도 똑같이 고친다. 두 폴더가 다르면 CI("하네스 사본 검사")가 실패한다
  - 확인: `node .github/scripts/check-harness-sync.mjs`

## 절대 규칙

- **사용자에게 보내는 답변, 커밋·PR·이슈, 주석, 문서는 한국어로 쓴다.** 코드 식별자와 명령어는 그대로 둔다
- **AI 에이전트는 어떤 경우에도 PR을 병합하지 않는다. 병합은 사람이 한다.**
  `gh pr merge`(`--auto` 포함), `gh api`로 병합 API를 부르는 것 모두 금지다. PR을 열고 사용자에게 병합을 요청한다
- **공개 저장소다.** 비밀값(토큰·비밀번호·키)·내부 IP·포트·서버 주소를 코드·커밋·이슈·PR·댓글에 쓰지 않는다 ([5.1](#51-공개-저장소))
- 의존성 추가나 버전 변경은 사용자 확인 후에만 한다
- 브랜치를 만들 때 이슈 번호는 필수다. 이슈가 없으면 먼저 이슈를 만들자고 제안한다

## 자주 쓰는 명령

```bash
./gradlew compileKotlin compileTestKotlin    # 컴파일 확인
./gradlew ktlintCheck                        # 코드 스타일 검사 (Kotlin 파일 커밋 전 필수)
./gradlew ktlintFormat                       # 스타일 자동 수정
./gradlew test --tests 'com.gsmsv.api.vm.*'  # 관련 테스트만 (4장)
node --test .claude/hooks/test/hooks.test.mjs  # .claude/hooks/를 고쳤을 때
node .github/scripts/check-harness-sync.mjs    # .claude/skills/를 고쳤을 때
BASE_REF=develop node .github/scripts/check-migrations.mjs  # 마이그레이션을 추가했을 때 (2.3)
date -u +V%Y%m%d%H%M%S                       # 새 마이그레이션 파일의 버전 (2.3)
```

- 전체 테스트(`./gradlew test`)는 로컬에서 돌리지 않는다. CI가 한다
- `ktlintCheck`가 실패하면 `ktlintFormat`으로 고친 뒤 다시 검사한다. `ktlintFormat`이 못 고치는 위반은 직접 고친다. 규칙을 끄거나 `@Suppress`로 피하지 않는다
- git pre-commit hook은 두지 않는다. 원격 검사는 CI가 한다

## 1. 깃

원본: [CONTRIBUTING 3~5장](.github/CONTRIBUTING.md). Claude Code와 Codex에서는 hook(`.claude/hooks/check-git-format.mjs`)이 형식을 검사한다. 규칙 값은 `.claude/hooks/lib/conventions.mjs`에 있다.

### 1.1 타입

`feat fix docs style refactor perf test build ci chore revert` (11종, 언제 쓰는지는 CONTRIBUTING 4장)

### 1.2 형식

| 대상 | 형식 | 예 |
|---|---|---|
| 브랜치 | `타입/이슈번호-설명` | `feat/12-vm-create-api` |
| 커밋·PR 제목 | `타입(scope)!: 한국어 설명` | `feat(vm): VM 생성 API 추가` |
| 이슈 제목 | `타입(scope): 한국어 설명` | `feat(vm): VM 생성 API` |
| develop → main PR 제목 | `vYYYYMMDD.N` | `v20261117.0` |

- 브랜치: 정규식 `^(feat|fix|docs|style|refactor|perf|test|build|ci|chore|revert)/[0-9]+-[a-z0-9]+(-[a-z0-9]+)*$`. 설명은 영어 소문자·숫자, 단어는 하이픈(`-`)으로 잇는다
- `(scope)`는 선택이다. 영어 소문자(`^[a-z][a-z0-9]*$`)이고, 값은 아래 둘 중 하나의 패키지 이름을 그대로 쓴다. 목록은 따로 관리하지 않는다. 여러 영역에 걸치거나 해당 영역이 없으면 뺀다
  - 도메인 패키지: `vm`, `team`, `user` …
  - `global` 하위 패키지: `config`, `response`, `exception`, `grn`, `authorization` …
- `!`는 호환성을 깨는 변경(API 계약 변경)에만 붙인다. 이슈 제목에는 쓰지 않는다
- 콜론 앞은 붙이고 뒤는 한 칸 띄운다. 설명은 한국어, 끝에 마침표 없음
- 커밋 타입은 커밋 내용에 맞춰 고른다 (브랜치 타입과 달라도 된다. 예: `feat` 브랜치 안의 `test` 커밋). PR 제목 타입은 브랜치 타입을 쓴다
- develop → main 릴리스 PR 제목은 `vYYYYMMDD.N`으로 고정이다 ([CONTRIBUTING 6장](.github/CONTRIBUTING.md)). 날짜는 한국 시간, N은 그날의 순번(0부터)이다. 릴리스 PR은 이슈 없이 만들고, 본문 맨 위에 릴리스 범위(main의 어느 커밋부터 develop의 어느 커밋까지)를 적는다. 절차는 `write-pr` 스킬의 "릴리스 PR" 절에 있다
- 한 PR에는 한 가지 일만. **PR 제목이 그대로 develop의 squash 커밋 메시지가 된다**

예: `feat(vm): VM 생성 API 추가`, `test(grn): GRN 파서 실패 케이스 추가`, `build: ktlint 도입`, `feat(vm)!: VM 응답 형식 변경`

### 1.3 라벨

이슈와 PR 모두 타입에 맞춰 `--label`로 붙인다.

| 타입 | 라벨 |
|---|---|
| `feat` | `enhancement` |
| `fix` | `bug` |
| `docs` | `documentation` |
| 나머지 | `chore` |

### 1.4 이슈·커밋·PR

- 이슈는 `create-issue` 스킬로 만든다
- 커밋은 `git-commit` 스킬, PR은 `write-pr` 스킬로 만든다. PR 리뷰는 `resolve-reviews` 스킬로 처리한다
- PR의 base는 `develop`이다. develop을 따라잡을 때는 `git fetch origin && git merge origin/develop` (rebase·force push는 하지 않는다)
- 커밋은 `git-commit` 스킬, PR은 `write-pr` 스킬로 만든다
- PR의 base는 `develop`이다 (릴리스 PR만 `main`). develop을 따라잡을 때는 `git fetch origin && git merge origin/develop` (rebase·force push는 하지 않는다)
- develop에 들어간 수정을 PR CI에 반영하려면 위처럼 병합한 뒤 push한다. GitHub Actions의 Re-run은 처음 실행 때의 develop 기준으로 다시 돌아서 반영되지 않는다
- CI를 살리는 수정은 다른 PR의 병합을 기다리지 않는 가장 작은 PR로 따로 올린다. 정리·리팩터링은 CI가 통과한 뒤 다른 PR에서 한다 (CI 수정이 다른 PR 병합을 기다리고, 그 PR은 CI를 기다리면 서로 막힌다)

### 1.5 충돌 해결

병렬 브랜치가 많아 병합할 때 한쪽 변경이 빠지는 사고가 났다. 충돌을 풀었으면 push하기 전에 아래를 확인한다.

- 충돌 표시(`<<<<<<<`, `=======`, `>>>>>>>`)가 남지 않았다: `git diff --check`, `git grep -nE '^(<<<<<<<|>>>>>>>)'`
- 파일이 중간에 잘리지 않았다. 충돌 난 파일은 끝까지 열어 본다
- `git checkout --ours`/`--theirs`로 파일을 통째로 골랐으면 `git diff <반대쪽 브랜치> -- <파일>`로 반대쪽에만 있던 변경이 빠지지 않았는지 본다
- 여러 PR이 함께 늘리는 곳(`ErrorCode`, 설정 파일, enum)에 같은 이름이 두 번 선언되지 않았다
- `./gradlew compileKotlin compileTestKotlin ktlintCheck`와 관련 테스트(4.1)가 통과한다

## 2. Kotlin 코드

### 2.1 언어

- ktlint(`ktlint_official` 스타일)를 따른다. 설정은 `.editorconfig`에 있다
- `!!` 금지 (테스트 제외). `lateinit`은 테스트와 Spring 주입에만 쓴다
- `val`과 읽기 전용 컬렉션(`List`, `Map`)을 먼저 쓴다
- 주석은 한국어로 "왜"만 적는다. KDoc은 공개 API에만 쓴다

### 2.2 Spring

- 생성자 주입만 쓴다 (필드 주입·setter 주입 금지)
- 요청·응답은 `data class` DTO로 만들고 이름은 `XxxRequest`/`XxxResponse`. 입력은 Bean Validation으로 검증한다
- `@Transactional`은 service에만 붙인다. 조회 메서드는 `@Transactional(readOnly = true)`
- 예외는 `ErrorCode` enum + `BusinessException` + `@RestControllerAdvice`로 처리한다
- 오류·응답 형식은 계약의 명세를 따른다
- 로깅은 kotlin-logging. 토큰·비밀번호·내부 IP는 로그에 남기지 않는다
- 설정 파일은 `application.yml`. 비밀값은 환경변수로만 받는다 (`${DB_PASSWORD}` 형태, 기본값에 실제 값 금지)

### 2.3 JPA·Flyway

- 엔티티는 `data class` 금지
- 상태는 엔티티 메서드로만 바꾼다 (외부에서 필드에 직접 대입하지 않는다)
- 연관관계는 기본 `FetchType.LAZY`
- 마이그레이션 파일 이름은 `V{UTC 타임스탬프}__{설명}.sql` (밑줄 2개, 설명은 영어 소문자 snake_case). 버전은 `date -u +V%Y%m%d%H%M%S`로 만든 14자리다 (예: `V20261114103000__create_port_forwards.sql`)
  - **번호를 순서대로 올리지 않는다.** 번호는 작성 시점에 정해지는데 순차 번호는 병합 순서를 뜻해서, 병렬 브랜치가 있으면 항상 겹친다. `V1`~`V10`은 이 규칙 전에 병합된 것이라 그대로 둔다
  - 그래서 `spring.flyway.out-of-order`를 켜 뒀다. **마이그레이션끼리 서로 의존하면 안 된다.** 다른 작업이 만드는 테이블을 참조해야 하면 두 작업을 한 PR로 합친다
- develop에 병합된 마이그레이션은 수정하지 않는다 (지우거나 이름을 바꾸는 것도 안 된다. 체크섬이 달라져 기동이 깨진다). 고칠 게 있으면 새 버전을 추가한다
- 위 두 규칙은 PR에서 `.github/scripts/check-migrations.mjs`가 검사한다 (CI의 "마이그레이션 검사")

## 3. 구조

### 3.1 패키지

```text
com.gsmsv.api
├── {도메인}/            예: vm, team, user
│   ├── controller
│   ├── service
│   ├── repository
│   ├── domain          엔티티
│   └── dto
├── global/
│   ├── config
│   ├── security
│   ├── exception
│   ├── response
│   ├── util
│   ├── grn             GRN 파서 (5.4)
│   └── authorization   자원 로더, 규칙표, listVisible (5.3)
└── infra/              Infra-V2 연동 클라이언트
```

### 3.2 의존 방향

- controller → service → repository. 반대 방향은 없다
- 다른 도메인의 repository를 직접 부르지 않는다. 그 도메인의 service를 통해 호출한다
- 엔티티는 controller 밖으로 내보내지 않는다. 응답은 DTO로 바꿔서 돌려준다
- Infra-V2 호출은 `infra` 패키지의 클라이언트로만 한다. 각 도메인 service가 부르고, 권한 로더를 통과한 뒤에만 부른다
- Kotlin과 Infra-V2(Go)의 역할 경계는 계약 `policies/kotlin-go-boundary.md`(34번)를 따른다

### 3.3 API는 계약 먼저

- 계약 `rules/api-rules.md` 1장(계약 먼저)을 따른다. API를 새로 만들거나 바꿀 때는 계약의 OpenAPI 명세가 먼저다
- **명세가 없는 API는 구현하지 않는다.** 명세가 없으면 사용자에게 Contracts-V2 PR을 먼저 올리자고 제안한다

## 4. 테스트

### 4.1 로컬에서 돌리는 범위

로컬에서는 관련 테스트만 돌린다.

1. 바뀐 클래스의 테스트
2. 같은 패키지의 테스트
3. 바뀐 클래스를 직접 쓰는 클래스의 테스트

```bash
./gradlew test --tests 'com.gsmsv.api.vm.service.VmServiceTest'
./gradlew test --tests 'com.gsmsv.api.vm.*'
```

- Testcontainers를 쓰는 테스트(DB 등)는 `@Tag("integration")`을 붙인다. `test`는 이 태그를 빼고 돌고, `integrationTest`가 이 태그만 돌린다 (Docker 필요). DB 스키마·repository·설정처럼 관련 부분이 바뀔 때만 로컬에서 돌린다
  ```bash
  ./gradlew integrationTest --tests 'com.gsmsv.api.vm.*'
  ```
- CI는 develop 대상 PR에서 `test`(단위)만, main 대상 PR(develop → main)에서는 `integrationTest`까지 돌린다
- Gradle 빌드 캐시가 켜져 있다 (`gradle.properties`의 `org.gradle.caching=true`)
- 결과는 **실패한 테스트와 원인만** 보고한다. 통과한 목록이나 전체 로그를 붙이지 않는다
- 로컬에 Docker가 없어 Testcontainers 테스트가 실패하면(`Could not find a valid Docker environment`) 코드 실패가 아니라 "환경 때문에 못 돌림"으로 보고한다. 통과로 치지 않고, PR Test plan에는 `- [ ]`로 두어 CI에 맡긴다

### 4.2 스타일

- JUnit 5 + MockK(springmockk). Mockito는 쓰지 않는다
- 테스트 이름은 백틱 한국어: ``fun `만료된 토큰이면 401을 돌려준다`()``
- 테스트 코드에서는 `!!`, `lateinit`을 써도 된다
- GRN·id 파서 테스트는 계약 `constants/resource-id.md` 6장의 맞는/틀린 id 목록을 그대로 쓴다

## 5. 보안

### 5.1 공개 저장소

- 비밀값을 실수로 올렸으면 커밋만 지우고 넘어가지 않는다. 바로 사용자에게 알린다 (교체가 필요하다)
- 보안 문제는 공개 이슈로 쓰지 않는다 ([SECURITY.md](.github/SECURITY.md))

### 5.2 계약 원본

규칙 내용(규칙표, GRN 형식, 접두사, 정규식, 404·403 기준)은 계약에만 있다. 권한이나 자원 접근 코드를 건드리기 전에 해당 문서를 읽는다. 아래 5.3·5.4에는 이 서버 코드에만 걸리는 규칙만 둔다.

| 규칙 | 계약 문서 |
|---|---|
| 21번 팀과 역할 (규칙표) | `rules/team-ownership.md`, `rules/authorization.md` 8장 |
| 22번 권한 판단 Layer | `rules/authorization.md` |
| 23번 자원 이름 규칙 (GRN 형식) | `rules/resource-naming.md` |
| 접두사·글자·길이·정규식 | `constants/resource-id.md` |

**(미정)** 은 계약이 아직 정하지 않은 항목이다. 지금 서버가 어떻게 동작하는지만 적는다. 계약이 정해지면 서버 코드와 이 문서를 함께 고친다.

(미정) 항목은 계약이 정해질 때까지 이 문서에만 남긴다. 작업이 (미정) 항목에 걸리면 그 작업의 이슈를 만들 때 정한다 (`create-issue` 스킬 1장).

- 이슈의 구현 방안에 고른 값과 이유를 적고 사용자와 맞춘다
- 완료 조건에 "계약 반영(Contracts-V2 PR)"과 "이 문서의 (미정) 표시 제거"를 넣는다

### 5.3 권한 판단 (22번)

어기면 보안 사고로 이어진다.

- 권한 판단은 이 서버의 **로더에서만** 한다 (`com.gsmsv.api.global.authorization`). Infra-V2에는 권한 판단 코드를 두지 않는다. Infra 호출은 로더를 통과한 뒤에만 한다
- 로더는 3종이다
  - `ServiceResourceLoader` (GRN): 파서 검사 → id로 DB 1회 조회 → DB 값으로 GRN을 다시 만들어 요청 GRN과 통째로 비교(다르면 404) → 규칙표 판단. 404·403 거부는 이유와 함께 로그 한 줄을 남긴다 (DB 감사 테이블에는 넣지 않는다)
  - `SubResourceLoader` (부모 GRN + 하위 id, 또는 하위 자원 표기): 하위 id 형식 검사 → 부모를 위 과정으로 통과시킨 뒤 하위 자원을 찾고, 실제 부모가 요청의 부모와 같은지 확인(다르면 404). 부모 GRN 없이 하위 id만으로 찾는 길은 두지 않는다
  - `TeamLoader` (팀 id): 팀 id 형식 검사 → 같은 규칙표로 판단하고 감사 로그를 남긴다. 팀 앞으로 VM·데이터베이스를 만드는 동작도 이 로더로 판단한다
- 오래 걸리는 작업(operation, `op-…`)은 `OperationLoader`로 판단한다. id 형식 검사 → DB 1회 조회 → 등록할 때 복사해 둔 대상 자원의 DB 소유자로 같은 규칙표 판단. 그래서 대상 자원이 지워진 뒤에도 보관 기간 동안 같은 기준으로 볼 수 있다. operation은 `OperationService.register`에 **로더가 돌려준 자원**을 넘겨서만 만든다
- 특정 자원이 없는 관리자 전용 동작(관리자 인프라 현황 등)은 `PlatformLoader`로 판단한다. `Grant.ADMIN_ONLY` 동작만 받고, 같은 `AuthorizationPolicy`를 지나며 감사 로그를 남긴다. 목록은 그 뒤에 `listVisible`로 꺼낸다
- 컨트롤러 메서드마다 `@RequirePermission(Action.X)`, `@Authenticated`, `@Public` 중 하나만 붙인다. 없거나 둘 이상이면 앱이 뜨지 않는다 (`EndpointAnnotationVerifier`). 테스트용 컨트롤러도 같다
  - 로더를 부르는 엔드포인트는 `@RequirePermission`을 달고, 로더에 같은 `Action`을 넘긴다. 다르거나 선언이 없으면 500으로 실패한다
  - `@Public`은 `SecurityConfig.PUBLIC_PATHS`에도 경로를 추가해야 열린다
- 자원 응답의 `permissions`는 `PermissionsResolver`로 만든다. 로더와 같은 규칙표를 쓴다
- 목록 조회는 같은 규칙표를 쓰는 `listVisible(user)`만 쓴다
- 서비스 자원 repository의 id 조회는 로더와 `listVisible` 밖에서 호출하지 않는다
  - 예외: operation 폴러·완료 처리기(`OperationCompletionHandler`)는 사용자 요청 경로가 아니다. 등록할 때 로더가 권한 판단을 이미 했으므로, operation에 저장된 대상 GRN을 `SystemActor`로 같은 로더에 넘겨 자원을 다시 읽는다. 요청에서 받은 엔티티를 작업에 넘겨 `save`하지 않는다 (재시작·커밋 실패 때 DB와 어긋난다)
- service는 id가 아니라 **로더가 돌려준 자원 객체**를 받는다
- controller·service에서 소유자·역할을 직접 비교하지 않는다. 팀 멤버십은 캐시하지 않는다
- 코드에서는 `Grant`가 규칙표의 범위이고, `Action`마다 `Grant` 하나를 붙인다. "본인"이 필요한 동작은 `TeamLoader`에 대상 사용자 id를 넘긴다
- 승인되지 않은 팀의 VM·데이터베이스 생성은 `TeamLoader`가 권한 판단 뒤에 검사하고 403(`TEAM_NOT_APPROVED`)을 돌려준다. 관리자도 같다
- **(미정)** 403 `details`의 키 이름. 지금 서버는 `details.required_role`, `details.actor_role`로 둔다 (계약 `rules/api-rules.md` 2.1, 이슈 없음)
- **(미정)** `SYSTEM`의 동작 범위. 지금 서버는 `SYSTEM`에 모든 동작을 허용한다 (계약 `rules/authorization.md` 8장, 이슈 없음)
- **(미정)** 개인 자원 소유자의 권한 범위. 지금 서버는 관리자 전용 동작을 뺀 모든 동작을 허용한다 (계약 `rules/authorization.md` 13장, 이슈 없음)
- **(미정)** 동작 이름 형식(`vm.delete`처럼 자원 접두사를 붙이는지)과 목록. 지금 `Action`은 자원 종류가 없는 enum이고, `@RequirePermission`도 문자열 대신 `Action`을 받는다. `permissions` 키는 `Action` 이름의 소문자(`delete`, `view_access_info`)다 (계약 `rules/api-rules.md` 3장, 이슈 없음)

### 5.4 GRN·id 파서 (23번)

- 파서는 이 저장소(`com.gsmsv.api.global.grn`)에 구현한다. 계약에는 정의만 둔다
  - `GrnParser`: 서비스 자원 GRN과 하위 자원 표기
  - `IdParser`: 사용자·팀 id, 하위 자원 id
  - 하위 자원이 붙을 수 있는 부모 종류는 `SubResourceType`에 있다
- 파서는 정규식으로 문자열 전체를 검사하고 **자원 id만** 돌려준다. 소유자 칸 값은 파서 밖으로 꺼내지 않고, 권한 판단에 쓰지 않는다
- **GRN 문자열을 직접 자르지 않는다** (`split`, `substring` 등 금지). 항상 파서를 쓴다
- 사용자·팀·하위 자원 id도 DB를 조회하기 전에 형식을 검사한다
- **(미정)** 형식 오류의 응답 코드. 지금 서버는 400(`INVALID_GRN`, `INVALID_RESOURCE_ID`)으로 둔다. 형식 오류는 존재 여부를 드러내지 않는다 (GSMSV/GSMSV-Contracts-V2#4)
- **(미정)** 형식은 맞지만 엔드포인트와 자원 종류가 다를 때(예: VM API에 `fn-` GRN)의 응답. 지금 서버는 400(`GRN_RESOURCE_TYPE_MISMATCH`)으로 둔다 (GSMSV/GSMSV-Contracts-V2#4)
- **(미정)** 하위 자원 표기의 정규식 표기. 지금 서버는 `^{서비스 자원 GRN}/{하위 접두사}-{무작위 8자}$`로 한 단계만 받는다 (GSMSV/GSMSV-Contracts-V2#5)
- **(미정)** 하위 자원이 그 부모 종류에 붙을 수 없을 때(예: 서버리스 함수 밑의 `snap-`) 정규식과 로더 중 어디서 거절할지. 지금 서버는 파서가 형식 오류로 거절한다 (GSMSV/GSMSV-Contracts-V2#5)

### 5.5 인증

- API 인증 토큰은 이 서버가 발급한 액세스 토큰(HS256 JWT)만 받는다. DataGSM 토큰은 로그인할 때 신원 확인에만 쓴다. 발급·검증은 `com.gsmsv.api.global.security.AccessTokenProvider` 한 곳에서 한다
- 토큰은 `Authorization: Bearer` 헤더를 먼저 보고, 없으면 쿠키에서 꺼낸다. CSRF 검사를 끈 대신 다른 사이트 요청(`Sec-Fetch-Site: cross-site`)에는 쿠키를 쓰지 않는다
- 인증 없이 여는 경로는 `SecurityConfig.PUBLIC_PATHS`에만 추가한다. 나머지는 모두 401(`UNAUTHENTICATED`)이다
- controller는 `@CurrentUser AuthenticatedUser`로 요청자를 받고, 로더에는 `toActor()`로 바꿔 넘긴다
- 서명 키(`JWT_SECRET`)는 환경 변수로만 받는다. 로컬에서도 `openssl rand -base64 32`로 만든 값을 넣어 실행한다
- 개발용 토큰 API(`POST /api/v2/dev/token`)는 `dev`·`local` 프로필에서만 빈을 만든다. 운영에서 열리게 바꾸지 않는다
- **(미정)** 토큰 쿠키 이름과 액세스 토큰 수명. 지금 서버는 `access_token`, 15분으로 둔다 (계약에 없음, 이슈 없음)
- **(미정)** 개발용 토큰 API의 명세. 개발 도구라 계약에 OpenAPI 명세가 없다 (이슈 없음)
