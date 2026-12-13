```kotlin
import io.cratis.fundamentals.concepts.ConceptAs
import io.cratis.arc.results.ValidationResult
import io.cratis.arc.validation.FundamentalsConceptValidator
import java.util.UUID
import org.springframework.stereotype.Component

// Members/MemberId.kt
data class MemberId(private val id: UUID) : ConceptAs<UUID> {
    override fun value(): UUID = id

    companion object {
        val NOT_SET = MemberId(UUID(0, 0))
        fun new(): MemberId = MemberId(UUID.randomUUID())
    }
}

// Members/MemberName.kt
data class MemberName(private val name: String) : ConceptAs<String> {
    override fun value(): String = name
}

@Component
class MemberNameValidator : FundamentalsConceptValidator<MemberName> {
    override val conceptType: Class<MemberName> = MemberName::class.java

    override fun validate(concept: MemberName): List<ValidationResult> =
        if (concept.value().isBlank()) listOf(ValidationResult.error("A name is required.")) else emptyList()
}
```
