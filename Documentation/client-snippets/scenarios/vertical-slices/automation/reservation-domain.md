```kotlin
import io.cratis.fundamentals.concepts.ConceptAs
import io.cratis.chronicle.events.EventType
import java.time.Instant
import java.util.UUID

// Reservations/ReservationId.kt
data class ReservationId(private val id: UUID) : ConceptAs<UUID> {
    override fun value(): UUID = id

    companion object {
        val NOT_SET = ReservationId(UUID(0, 0))
        fun new(): ReservationId = ReservationId(UUID.randomUUID())
    }
}

// Reservations/ISBN.kt
data class ISBN(private val isbn: String) : ConceptAs<String> {
    override fun value(): String = isbn

    companion object {
        val NOT_SET = ISBN("")
    }
}

// Reservations/ReservationEvents.kt

/** Records a book held for a member until the collection deadline. */
@EventType
data class BookReserved(val isbn: ISBN, val memberId: MemberId, val expiresAt: Instant)

/** Records that a reservation was canceled without collection. */
@EventType
data class ReservationCancelled(val isbn: ISBN, val memberId: MemberId)

/** Records that the member collected the reserved book. */
@EventType
data class BookBorrowedFromReservation(val isbn: ISBN, val memberId: MemberId)
```
