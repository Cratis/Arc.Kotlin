```java
import io.cratis.fundamentals.concepts.ConceptAs;
import io.cratis.arc.results.ValidationResult;
import io.cratis.arc.validation.FundamentalsConceptValidator;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Component;

// Authors/AuthorId.java
public record AuthorId(UUID value) implements ConceptAs<UUID> {
    public static final AuthorId NOT_SET = new AuthorId(new UUID(0, 0));

    public static AuthorId newId() {
        return new AuthorId(UUID.randomUUID());
    }
}

// Authors/AuthorName.java
public record AuthorName(String value) implements ConceptAs<String> { }

// Authors/AuthorNameValidator.java
@Component
public final class AuthorNameValidator implements FundamentalsConceptValidator<AuthorName> {
    @Override
    public Class<AuthorName> getConceptType() {
        return AuthorName.class;
    }

    @Override
    public List<ValidationResult> validate(AuthorName concept) {
        return concept.value().isBlank()
            ? List.of(ValidationResult.error("A name is required."))
            : List.of();
    }
}
```
