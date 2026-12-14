```java
@Bean
SecurityFilterChain applicationChain(HttpSecurity http, ArcForwardedIdentityAuthenticationFilter forwardedIdentity) throws Exception {
    http.addFilterBefore(forwardedIdentity, AnonymousAuthenticationFilter.class);
    http.authorizeHttpRequests(rules -> rules.anyRequest().authenticated());
    http.exceptionHandling(errors -> errors.authenticationEntryPoint(
        (request, response, failure) -> response.setStatus(401)));
    return http.build();
}
```
