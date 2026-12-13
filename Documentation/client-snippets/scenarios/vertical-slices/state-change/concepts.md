```kotlin
import io.cratis.fundamentals.concepts.ConceptAs
import io.cratis.arc.results.ValidationResult
import io.cratis.arc.validation.FundamentalsConceptValidator
import java.util.UUID
import org.springframework.stereotype.Component

// Authors/AuthorId.kt
data class AuthorId(private val id: UUID) : ConceptAs<UUID> {
    override fun value(): UUID = id

    companion object {
        val NOT_SET = AuthorId(UUID(0, 0))
        fun new(): AuthorId = AuthorId(UUID.randomUUID())
    }
}

// Authors/AuthorName.kt
data class AuthorName(private val name: String) : ConceptAs<String> {
    override fun value(): String = name
}

@Component
class AuthorNameValidator : FundamentalsConceptValidator<AuthorName> {
    override val conceptType: Class<AuthorName> = AuthorName::class.java

    override fun validate(concept: AuthorName): List<ValidationResult> =
        if (concept.value().isBlank()) listOf(ValidationResult.error("A name is required.")) else emptyList()
}
```
