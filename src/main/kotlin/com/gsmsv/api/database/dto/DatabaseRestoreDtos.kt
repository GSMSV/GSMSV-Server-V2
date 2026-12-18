package com.gsmsv.api.database.dto

import com.gsmsv.api.operation.dto.OperationRefResponse

/** 7.12 복원 요청. [confirmName]은 DB의 현재 이름과 정확히 같아야 한다 (공백 제거·대소문자 무시 없음) */
data class RestoreBackupRequest(
    val confirmName: String,
)

/** 7.12 복원의 `202` 응답 (계약 `RestoreOperationResponse`) */
data class RestoreOperationResponse(
    val operation: OperationRefResponse,
    val resource: DatabaseOperationResource,
    val preRestoreBackup: PreRestoreBackupRef,
)

/** 덮어쓰기 전에 남기는 복원 직전 백업. 복원이 잘못되면 이 백업으로 다시 복원해 되돌린다 */
data class PreRestoreBackupRef(
    val id: String,
)
