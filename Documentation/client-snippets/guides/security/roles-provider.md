```kotlin
@Bean
@Order(10)
fun rolesFromMembership(memberships: Memberships): RolesProvider = RolesProvider { principal, _ ->
    val roles = memberships.rolesOf(principal.id)
    if (roles == null) {
        RolesResult.failed(AuthenticationFailureReason.of("membership-unavailable"))
    } else {
        RolesResult.provided(roles)
    }
}
```
