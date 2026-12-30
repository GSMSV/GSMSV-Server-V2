package com.gsmsv.api.infra.health

import com.gsmsv.api.global.exception.BusinessException
import com.gsmsv.api.infra.config.InfraProfiles
import org.springframework.context.annotation.Profile
import org.springframework.stereotype.Component
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference

/**
 * Go 연동 전까지 쓰는 모의 구현 (`dev`·`local`). 다른 모의 클라이언트의 기억이 서버와 함께 사라지므로 서버가 뜰 때마다 `boot_id`도 새로 정한다.
 * [restart]로 Infra가 다시 뜬 것을 흉내 낸다. [failWith]를 지정하면 다음 호출부터 그 오류로 실패한다.
 */
@Component
@Profile(InfraProfiles.MOCK)
class FakeInfraHealthClient : InfraHealthClient {
    private val current = AtomicReference(newBootId())
    private val failure = AtomicReference<BusinessException?>(null)

    fun restart(bootId: String = newBootId()) = current.set(bootId)

    fun failWith(exception: BusinessException?) = failure.set(exception)

    override fun bootId(): String {
        failure.get()?.let { throw it }
        return current.get()
    }

    private companion object {
        fun newBootId() = "boot-fake-${UUID.randomUUID()}"
    }
}
