```kotlin
import io.cratis.fundamentals.concepts.ConceptAs
import java.util.UUID

data class AuthorId(private val id: UUID) : ConceptAs<UUID> {
    override fun value(): UUID = id

    companion object {
        fun new(): AuthorId = AuthorId(UUID.randomUUID())
    }
}
```
