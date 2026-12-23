package com.gsmsv.api.global.lifecycle

import com.gsmsv.api.global.authorization.OwnedResource
import java.time.Instant

/**
 * 만료 시각이 있는 서비스 자원(VM·데이터베이스·앱). 수명 규칙은 Contracts-V2 기능별 정책 8번 "자원 수명 공통 처리"를 따른다.
 */
interface ExpiringResource : OwnedResource {
    val name: String
    val expiresAt: Instant
    val lifecycleStatus: LifecycleStatus
}

/** 수명 처리에서 보는 상태. 도메인마다 다른 상태 이름을 여기로 모은다 */
enum class LifecycleStatus {
    ACTIVE,
    SUSPENDED,

    /** 만들기 실패. 멈출 것이 없어 정지를 건너뛰고 삭제 시각에 지운다 */
    FAILED,

    /** 삭제 작업 중이거나, 지난 삭제가 실패해 삭제 중으로 남은 자원 */
    DELETING,

    /** 만드는 중·복원 중처럼 수명 처리를 미루는 상태 */
    BUSY,
}
