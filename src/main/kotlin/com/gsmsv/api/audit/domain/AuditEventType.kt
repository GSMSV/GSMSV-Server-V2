package com.gsmsv.api.audit.domain

/**
 * 감사 대상 동작. 비밀번호를 보여 주거나 파일을 내보내거나 되돌릴 수 없는 변경을 하는 동작이다.
 *
 * DB 칸에는 이름을 문자열로 저장하고 CHECK를 두지 않아, 동작을 추가해도 마이그레이션이 필요 없다.
 * 동작 이름 형식은 Contracts-V2가 아직 정하지 않았다 (authorization 13장). 정해지면 이름을 맞추고
 * 이미 저장된 값은 새 마이그레이션으로 옮긴다.
 */
enum class AuditEventType {
    /** 데이터베이스 접속 정보(비밀번호 포함)를 봤다 */
    DATABASE_CREDENTIALS_READ,
    DATABASE_PASSWORD_ROTATE,
    DATABASE_DELETE,
    DATABASE_BACKUP_DOWNLOAD,
    DATABASE_BACKUP_RESTORE,

    /** 관리자가 삭제된 데이터베이스를 백업에서 되살렸다 */
    DATABASE_DELETED_RECOVER,

    /** VM 초기 비밀번호를 봤다 */
    VM_CREDENTIALS_READ,

    /** VM 전원을 켜거나 끄거나 다시 시작하도록 맡겼다 */
    VM_POWER,

    /** VM 사양 변경을 맡겼다 */
    VM_RESIZE,
    USER_CONNECTION_CREATE,
    USER_CONNECTION_DELETE,
    VM_DELETE,
    TEAM_DISSOLUTION_REQUESTED,
    TEAM_DISSOLUTION_APPROVED,

    /** 관리자가 팀 신청을 승인하거나 거절했다 */
    TEAM_APPROVED,
    TEAM_REJECTED,
    TEAM_DEVOPS_GRANTED,
    TEAM_DEVOPS_REVOKED,
    TEAM_LEADER_TRANSFERRED,

    /** 서비스의 GitHub·이미지 소스를 바꿨다 (저장소 연결 변경) */
    APP_SERVICE_SOURCE_CHANGE,

    /** 서비스의 비공개 레지스트리 인증 정보를 넣거나 바꾸거나 지웠다. 값은 남기지 않는다 */
    APP_SERVICE_REGISTRY_AUTH_CHANGE,

    /** 칸(서비스 × 환경)에 연결한 DB를 바꾸거나 연결을 끊었다 */
    APP_CELL_DATABASE_CONNECTION_CHANGE,

    /** 만료 시각이 지나 SYSTEM이 자원을 정지했다. 만료 삭제는 각 자원의 삭제 동작(`vm_delete` 등)으로 남긴다 */
    EXPIRY_SUSPEND,

    /** 칸의 비밀 변수를 넣거나 바꾸거나 지웠다. 이름과 동작만 남기고 값은 남기지 않는다 */
    APP_CELL_SECRET_VARIABLE_CHANGE,
    ;

    /** API에 보이는 이름. 계약 audit 명세의 `AuditEventType`은 소문자 snake_case다 */
    val value: String
        get() = name.lowercase()

    companion object {
        /** API 이름으로 찾는다. 없는 이름이면 null */
        fun fromValue(value: String): AuditEventType? = entries.find { it.value == value }
    }
}
