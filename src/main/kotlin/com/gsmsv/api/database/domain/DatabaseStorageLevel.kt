package com.gsmsv.api.database.domain

/** 소유자의 공유형 용량 합계가 한도에 얼마나 찼는지. 뒤로 갈수록 높은 단계다 (Contracts-V2 `services/database.md` 7장) */
enum class DatabaseStorageLevel {
    NORMAL,

    /** 한도의 80% 이상 */
    WARNING,

    /** 한도를 넘었다. 쓰기 금지다 */
    FULL,
    ;

    companion object {
        private const val WARNING_RATIO = 0.8

        fun of(
            usedGib: Double,
            limitGib: Double,
        ): DatabaseStorageLevel =
            when {
                usedGib > limitGib -> FULL
                usedGib >= limitGib * WARNING_RATIO -> WARNING
                else -> NORMAL
            }
    }
}
