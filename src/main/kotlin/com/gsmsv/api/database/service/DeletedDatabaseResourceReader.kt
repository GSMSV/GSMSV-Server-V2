package com.gsmsv.api.database.service

import com.gsmsv.api.database.domain.Database
import com.gsmsv.api.database.repository.DatabaseRepository
import com.gsmsv.api.global.authorization.Owner
import com.gsmsv.api.global.authorization.ServiceResourceReader
import com.gsmsv.api.global.grn.ResourceType
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional

/**
 * 삭제 표시된 DB만 돌려주는 조회 포트. 관리자가 삭제된 DB를 되살릴 때(11.12)만 로더에 넘긴다.
 *
 * 일반 경로는 [DatabaseResourceReader]를 쓰므로 삭제된 행이 보이지 않는다. 같은 로더를 지나므로 GRN 형식 검사와
 * DB 값으로 다시 만든 GRN 비교(다르면 404)는 일반 자원과 같다.
 */
@Component
class DeletedDatabaseResourceReader(
    private val databaseRepository: DatabaseRepository,
) : ServiceResourceReader<Database> {
    override val type: ResourceType = ResourceType.DATABASE

    @Transactional(readOnly = true)
    override fun findById(id: String): Database? = databaseRepository.findByIdAndDeletedAtIsNotNull(id)

    @Transactional(readOnly = true)
    override fun findAll(): List<Database> = databaseRepository.findAllByDeletedAtIsNotNull()

    @Transactional(readOnly = true)
    override fun findAllByOwners(owners: Collection<Owner>): List<Database> = findAll().filter { it.owner in owners }
}
