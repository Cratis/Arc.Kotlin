```java
@Bean
@Order(10)
AsyncRolesProvider rolesFromMembership(Memberships memberships) {
    return (principal, context) -> memberships.rolesOf(principal.getId())
        .thenApply(roles -> roles == null
            ? RolesResult.failed(AuthenticationFailureReason.of("membership-unavailable"))
            : RolesResult.provided(roles));
}
```
