package com.gsmsv.api.database.dto

import jakarta.validation.constraints.NotBlank

/**
 * 11.12 삭제된 DB 되살리기 요청 (계약 `RestoreDeletedDatabaseRequest`).
 *
 * [backupFile]의 형식은 계약이 아직 정하지 않았다. 지금 서버는 삭제된 DB의 백업 id(`backup-…`)로 받는다.
 * [owner]는 원래 소유자(탈퇴·해체)가 없을 때만 보내는 `user-…`·`team-…`다.
 */
data class RestoreDeletedDatabaseRequest(
    @field:NotBlank
    val backupFile: String,
    val owner: String? = null,
)
