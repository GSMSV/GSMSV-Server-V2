package com.gsmsv.api

import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import

/**
 * Flyway가 적용된 실제 PostgreSQL로 컨텍스트를 띄워, 엔티티 매핑과 마이그레이션이 맞는지(`ddl-auto: validate`) 확인한다.
 * CI "앱 기동 검사"가 develop 대상 PR마다 이 클래스만 돌린다 (#283). 클래스 이름을 바꾸면 ci.yml도 함께 고친다.
 */
@Import(TestcontainersConfiguration::class)
// 테스트 전용 서명 키다. 실제 서버의 키가 아니다
@SpringBootTest(properties = ["gsmsv.security.jwt.secret=dGVzdC1vbmx5LWtleS10ZXN0LW9ubHkta2V5LXRlc3Q="])
@Tag("integration")
class GsmsvServerV2ApplicationTests {
    @Test
    fun contextLoads() {
    }
}
