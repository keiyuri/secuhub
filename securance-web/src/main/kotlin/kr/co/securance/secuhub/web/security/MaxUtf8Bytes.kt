package kr.co.securance.secuhub.web.security

import jakarta.validation.Constraint
import jakarta.validation.ConstraintValidator
import jakarta.validation.ConstraintValidatorContext
import jakarta.validation.Payload
import kotlin.reflect.KClass

/** BCrypt가 받는 비밀번호 상한(바이트). 넘으면 인코더가 예외를 던진다. */
const val BCRYPT_MAX_BYTES = 72

/** UTF-8 바이트 수 상한. 글자 수 제한만으로는 한글이 섞인 비밀번호가 BCrypt 한도를 넘는 것을 막지 못한다. */
@Target(AnnotationTarget.FIELD)
@Retention(AnnotationRetention.RUNTIME)
@Constraint(validatedBy = [MaxUtf8BytesValidator::class])
annotation class MaxUtf8Bytes(
    val value: Int,
    val message: String,
    val groups: Array<KClass<*>> = [],
    val payload: Array<KClass<out Payload>> = [],
)

class MaxUtf8BytesValidator : ConstraintValidator<MaxUtf8Bytes, String> {
    private var limit = 0

    override fun initialize(constraint: MaxUtf8Bytes) {
        limit = constraint.value
    }

    override fun isValid(value: String?, context: ConstraintValidatorContext): Boolean =
        value == null || value.toByteArray(Charsets.UTF_8).size <= limit
}
