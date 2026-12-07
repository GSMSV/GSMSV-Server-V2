package com.gsmsv.api.global.exception

import org.springframework.http.HttpStatus

// 공통 code 목록은 Contracts-V2가 아직 정하지 않았다 (api-rules 3장). 정해지면 이름을 맞춘다 (#18)
enum class ErrorCode(
    val status: HttpStatus,
    val message: String,
) {
    INVALID_REQUEST(HttpStatus.BAD_REQUEST, "요청 형식이 올바르지 않습니다."),
    VALIDATION_FAILED(HttpStatus.BAD_REQUEST, "입력값이 올바르지 않습니다."),
    LOCKED_CATEGORY(HttpStatus.BAD_REQUEST, "끌 수 없는 필수 알림입니다."),
    UNKNOWN_FIELD(HttpStatus.BAD_REQUEST, "알 수 없는 필드가 있습니다."),
    INVALID_CURSOR(HttpStatus.BAD_REQUEST, "커서 형식이 올바르지 않습니다."),
    INVALID_GRN(HttpStatus.BAD_REQUEST, "GRN 형식이 올바르지 않습니다."),
    GRN_RESOURCE_TYPE_MISMATCH(HttpStatus.BAD_REQUEST, "이 API에서 다룰 수 없는 자원 종류입니다."),
    INVALID_RESOURCE_ID(HttpStatus.BAD_REQUEST, "id 형식이 올바르지 않습니다."),
    NOT_ENROLLED(HttpStatus.FORBIDDEN, "재학생만 로그인할 수 있습니다."),
    ACCOUNT_INACTIVE(HttpStatus.FORBIDDEN, "비활성화된 계정입니다."),
    OAUTH_STATE_INVALID(HttpStatus.BAD_REQUEST, "로그인 요청을 확인하지 못했습니다. 다시 시도해 주세요."),
    OAUTH_EXCHANGE_FAILED(HttpStatus.BAD_REQUEST, "DataGSM 인증을 확인하지 못했습니다."),
    GITHUB_WEBHOOK_SIGNATURE_INVALID(HttpStatus.UNAUTHORIZED, "GitHub webhook 서명을 확인하지 못했습니다."),
    GITHUB_WEBHOOK_NOT_CONFIGURED(HttpStatus.SERVICE_UNAVAILABLE, "GitHub webhook 설정을 사용할 수 없습니다."),
    REGISTRY_AUTH_NOT_CONFIGURED(HttpStatus.SERVICE_UNAVAILABLE, "비공개 레지스트리 인증 정보 저장을 사용할 수 없습니다."),
    ALREADY_LINKED(HttpStatus.CONFLICT, "이미 다른 계정에 연결된 외부 계정입니다."),
    CONNECTION_EXISTS(HttpStatus.CONFLICT, "이미 연결된 계정입니다."),
    CONFIRMATION_MISMATCH(HttpStatus.BAD_REQUEST, "확인 값이 대상과 다릅니다."),
    UNAUTHENTICATED(HttpStatus.UNAUTHORIZED, "인증이 필요합니다."),
    ACCESS_DENIED(HttpStatus.FORBIDDEN, "이 동작을 할 권한이 없습니다."),
    ALREADY_EXISTS(HttpStatus.CONFLICT, "이미 사용 중인 이름입니다."),
    ALREADY_MEMBER(HttpStatus.CONFLICT, "이미 팀원입니다."),
    CANNOT_REMOVE_LEADER(HttpStatus.CONFLICT, "팀장은 팀에서 제외할 수 없습니다."),
    LAST_TEAM_MEMBER(HttpStatus.CONFLICT, "마지막 팀원은 탈퇴할 수 없습니다."),
    CONFLICT(HttpStatus.CONFLICT, "요청이 현재 상태와 충돌합니다."),
    NOT_SUPPORTED_FOR_DEDICATED(HttpStatus.CONFLICT, "전용형에서는 지원하지 않는 동작입니다."),
    EXTENSION_NOT_YET_AVAILABLE(HttpStatus.CONFLICT, "아직 사용 기간을 연장할 수 없습니다."),
    TEAM_NOT_APPROVED(HttpStatus.FORBIDDEN, "승인되지 않은 팀은 이 동작을 할 수 없습니다."),
    INVITATION_EMAIL_MISMATCH(HttpStatus.FORBIDDEN, "초대 대상 이메일과 로그인한 계정이 다릅니다."),
    GITHUB_ACCOUNT_MISMATCH(HttpStatus.FORBIDDEN, "설치된 GitHub 계정이 연결할 수 있는 계정과 다릅니다."),
    RESOURCE_NOT_FOUND(HttpStatus.NOT_FOUND, "자원을 찾을 수 없습니다."),
    NOT_FOUND(HttpStatus.NOT_FOUND, "연결을 찾을 수 없습니다."),
    GONE(HttpStatus.GONE, "초대가 만료되었거나 더 이상 유효하지 않습니다."),
    VM_NO_INTERNAL_IP(HttpStatus.CONFLICT, "VM에 내부 IP가 아직 없습니다."),

    // VM 관리의 409 오류 (Contracts-V2 openapi/vm.yaml 오류 표)
    VM_NOT_READY(HttpStatus.CONFLICT, "만드는 중이거나 만들지 못한 VM입니다."),
    VM_EXPIRED(HttpStatus.CONFLICT, "만료로 정지된 VM입니다. 사용 기간을 연장한 뒤 다시 시도해 주세요."),
    VM_INITIALIZING(HttpStatus.CONFLICT, "VM 초기 설정이 아직 끝나지 않았습니다. 잠시 뒤 다시 시도해 주세요."),
    OPERATION_IN_PROGRESS(HttpStatus.CONFLICT, "이 VM에 끝나지 않은 작업이 있습니다. 작업이 끝난 뒤 다시 시도해 주세요."),
    DISK_SHRINK_NOT_ALLOWED(HttpStatus.UNPROCESSABLE_CONTENT, "SSD는 줄일 수 없습니다."),

    // 같은 code는 상태도 하나다. 네트워크 명세(network.yaml)는 개수 한도 초과를 422, 앱 명세(app.yaml)는 409로 정했다
    QUOTA_EXCEEDED(HttpStatus.UNPROCESSABLE_CONTENT, "개수 한도를 초과했습니다."),
    APP_QUOTA_EXCEEDED(HttpStatus.CONFLICT, "앱 개수 한도를 초과했습니다."),
    APP_SUSPENDED(HttpStatus.CONFLICT, "만료로 정지된 앱입니다. 사용 기간을 연장한 뒤 다시 시도해 주세요."),
    WRITE_LOCKED_OWNER(HttpStatus.UNPROCESSABLE_CONTENT, "용량을 넘어 쓰기가 막힌 상태라 새 DB를 만들 수 없습니다."),
    IDEMPOTENCY_KEY_REUSED(HttpStatus.UNPROCESSABLE_CONTENT, "같은 Idempotency-Key로 다른 요청을 보냈습니다."),

    // VM 생성의 422 오류 (Contracts-V2 openapi/vm.yaml VmCreateUnprocessable)
    BELOW_MIN_SPEC(HttpStatus.UNPROCESSABLE_CONTENT, "고른 운영체제의 최소 사양보다 작습니다."),
    OVER_QUOTA_LEGACY(HttpStatus.UNPROCESSABLE_CONTENT, "이미 한도보다 많이 쓰고 있어 새로 만들 수 없습니다."),
    POOL_EXHAUSTED(HttpStatus.UNPROCESSABLE_CONTENT, "전체 자원이 부족해 지금은 만들 수 없습니다."),
    NO_NODE_CAPACITY(HttpStatus.UNPROCESSABLE_CONTENT, "이 사양이 들어갈 자리가 없습니다. 사양을 줄여 다시 시도해 주세요."),
    ENDPOINT_NOT_FOUND(HttpStatus.NOT_FOUND, "요청한 API가 없습니다."),
    METHOD_NOT_ALLOWED(HttpStatus.METHOD_NOT_ALLOWED, "이 API에서 지원하지 않는 HTTP 메서드입니다."),
    UNSUPPORTED_MEDIA_TYPE(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "지원하지 않는 Content-Type입니다."),
    PAYLOAD_TOO_LARGE(HttpStatus.PAYLOAD_TOO_LARGE, "업로드 파일 크기가 제한을 초과했습니다."),
    UNSUPPORTED_IMAGE(HttpStatus.BAD_REQUEST, "지원하지 않는 이미지 형식입니다."),
    RATE_LIMITED(HttpStatus.TOO_MANY_REQUESTS, "요청이 너무 많습니다. 잠시 후 다시 시도해 주세요."),
    GATEWAY_SYNC_FAILED(HttpStatus.BAD_GATEWAY, "게이트웨이 반영에 실패했습니다."),
    UPSTREAM_UNAVAILABLE(HttpStatus.SERVICE_UNAVAILABLE, "가상화 서버가 응답하지 않습니다."),
    NO_FREE_PORT(HttpStatus.SERVICE_UNAVAILABLE, "빈 외부 포트를 찾지 못했습니다. 잠시 후 다시 시도해 주세요."),
    INTERNAL(HttpStatus.INTERNAL_SERVER_ERROR, "서버 내부 오류가 발생했습니다."),
}
