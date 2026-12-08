package com.gsmsv.api.global.lock

/**
 * 폴러·스케줄러가 [AdvisoryLock.tryLock]으로 잡는 숫자 키. 한 곳에 모아 겹치지 않게 한다 (#242).
 *
 * 값을 바꾸면 배포 중 옛 서버와 새 서버가 서로를 막지 못한다. 서버가 여러 대면 한 번에 바꿔 배포한다.
 */
enum class PollLockKey(
    val id: Long,
) {
    DATABASE_BACKUP(7_770_077L),
    OPERATION_JOB_POLL(7_770_078L),
    OPERATION_CLEANUP(7_770_079L),
    APP_DELETION(7_770_080L),
    DATABASE_DELETION(7_770_081L),
    DATABASE_RESTORE(7_770_082L),
    DATABASE_PROVISION(7_770_083L),

    // 예전에는 DB 삭제 폴러와 같은 7_770_081을 써서 두 폴러가 서로의 차례를 막았다
    APP_SERVICE_DELETION(7_770_084L),
    RESOURCE_LIFECYCLE(7_770_090L),
}
