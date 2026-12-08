package com.gsmsv.api.database.dto

import jakarta.validation.constraints.NotBlank

/**
 * 11.12 삭제된 DB 되살리기 요청 (계약 `RestoreDeletedDatabaseRequest`).
 *
 * [backupFile]은 삭제된 DB의 백업 id(`backup-…`)다.
 * [owner]는 원래 소유자(탈퇴·해체)가 없을 때만 보내는 `user-…`·`team-…`다. 원래 소유자와 같은 값은 보내지 않은 것과 같다.
 */
data class RestoreDeletedDatabaseRequest(
    @field:NotBlank
    val backupFile: String,
    val owner: String? = null,
)
