package com.gsmsv.api.global.json

import tools.jackson.core.JsonParser
import tools.jackson.databind.BeanProperty
import tools.jackson.databind.DeserializationContext
import tools.jackson.databind.JavaType
import tools.jackson.databind.ValueDeserializer
import tools.jackson.databind.annotation.JsonDeserialize

/**
 * PATCH 요청에서 "보내지 않음"(값 유지)과 "null로 보냄"(지움)을 구별한다.
 *
 * 기본값([absent])은 JSON에 그 키가 없을 때 그대로 남는다. 키가 있으면(값이 null이어도) [PatchableDeserializer]가 돈다.
 */
@JsonDeserialize(using = PatchableDeserializer::class)
class Patchable<T> private constructor(
    val isPresent: Boolean,
    private val raw: T?,
) {
    /** @throws IllegalStateException [isPresent]가 아닐 때. 먼저 확인하고 읽는다 */
    val value: T?
        get() {
            check(isPresent) { "보내지 않은 값은 읽을 수 없습니다." }
            return raw
        }

    companion object {
        fun <T> of(value: T?): Patchable<T> = Patchable(true, value)

        @Suppress("UNCHECKED_CAST")
        fun <T> absent(): Patchable<T> = ABSENT as Patchable<T>

        private val ABSENT = Patchable<Any?>(false, null)
    }
}

/** [Patchable]의 내부 타입은 역직렬화 대상 프로퍼티의 제네릭 타입 인자에서 찾는다 (Jackson 3 `createContextual`) */
class PatchableDeserializer(
    private val contentType: JavaType? = null,
) : ValueDeserializer<Patchable<Any?>>() {
    override fun deserialize(
        parser: JsonParser,
        ctxt: DeserializationContext,
    ): Patchable<Any?> {
        val type = requireNotNull(contentType) { "Patchable의 내부 타입을 알 수 없습니다." }
        val deserializer = ctxt.findContextualValueDeserializer(type, null)
        return Patchable.of(deserializer.deserialize(parser, ctxt))
    }

    override fun getNullValue(ctxt: DeserializationContext): Patchable<Any?> = Patchable.of(null)

    override fun getAbsentValue(ctxt: DeserializationContext): Patchable<Any?> = Patchable.absent()

    override fun createContextual(
        ctxt: DeserializationContext,
        property: BeanProperty?,
    ): ValueDeserializer<*> {
        val wrapperType = property?.type ?: ctxt.contextualType ?: return this
        return PatchableDeserializer(wrapperType.containedType(0))
    }
}
