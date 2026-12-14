```kotlin
@Bean
fun applicationChain(http: HttpSecurity, forwardedIdentity: ArcForwardedIdentityAuthenticationFilter): SecurityFilterChain {
    http.addFilterBefore(forwardedIdentity, AnonymousAuthenticationFilter::class.java)
    http.authorizeHttpRequests { rules -> rules.anyRequest().authenticated() }
    http.exceptionHandling { errors ->
        errors.authenticationEntryPoint { _, response, _ -> response.status = 401 }
    }
    return http.build()
}
```
