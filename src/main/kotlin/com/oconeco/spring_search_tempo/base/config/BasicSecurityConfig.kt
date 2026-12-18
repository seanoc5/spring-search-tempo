package com.oconeco.spring_search_tempo.base.config

import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.http.HttpMethod
import org.springframework.security.authentication.AuthenticationManager
import org.springframework.security.config.Customizer
import org.springframework.security.config.annotation.authentication.configuration.AuthenticationConfiguration
import org.springframework.security.config.annotation.web.builders.HttpSecurity
import org.springframework.security.crypto.factory.PasswordEncoderFactories
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.security.authorization.AuthenticatedAuthorizationManager
import org.springframework.security.authorization.AuthorityAuthorizationManager
import org.springframework.security.authorization.AuthorizationDecision
import org.springframework.security.authorization.AuthorizationManager
import org.springframework.security.authorization.AuthorizationManagers
import org.springframework.security.web.access.intercept.RequestAuthorizationContext
import org.springframework.security.web.SecurityFilterChain
import org.springframework.security.web.access.AccessDeniedHandler
import jakarta.servlet.http.HttpServletResponse
import org.springframework.security.web.authentication.rememberme.JdbcTokenRepositoryImpl
import org.springframework.security.web.authentication.rememberme.PersistentTokenRepository
import com.oconeco.spring_search_tempo.base.ApiTokenService
import com.oconeco.spring_search_tempo.base.service.BasicUserDetailsService
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter
import org.springframework.security.web.util.matcher.RequestMatcher
import javax.sql.DataSource


@Configuration
class BasicSecurityConfig(
    private val dataSource: DataSource,
    private val basicUserDetailsService: BasicUserDetailsService,
    private val apiTokenService: ApiTokenService,
    @org.springframework.beans.factory.annotation.Value("\${app.security.remember-me-key}")
    private val rememberMeKey: String,
    @org.springframework.beans.factory.annotation.Value("\${app.security.remember-me-cookie-name}")
    private val rememberMeCookieName: String,
    @org.springframework.beans.factory.annotation.Value("\${app.security.remember-me-validity-days:30}")
    private val rememberMeValidityDays: Int,
    @org.springframework.beans.factory.annotation.Value("\${app.security.remember-me-always:true}")
    private val alwaysRememberMe: Boolean,
    @org.springframework.beans.factory.annotation.Value("\${app.security.remember-me-persistent:true}")
    private val persistentRememberMe: Boolean
) {

    /** Authenticated and not via a personal access token. */
    private val signedInHumanOnly: AuthorizationManager<RequestAuthorizationContext> =
        AuthorizationManagers.allOf(
            AuthenticatedAuthorizationManager.authenticated<RequestAuthorizationContext>(),
            AuthorizationManager { auth, _ -> AuthorizationDecision(auth.get() !is ApiTokenAuthentication) }
        )

    @Bean
    fun passwordEncoder(): PasswordEncoder {
        // creates hashes with {bcrypt} prefix
        return PasswordEncoderFactories.createDelegatingPasswordEncoder()
    }

    @Bean
    @Throws(Exception::class)
    fun authenticationManager(authenticationConfiguration: AuthenticationConfiguration):
            AuthenticationManager = authenticationConfiguration.authenticationManager

    /**
     * Persistent token repository for remember-me functionality.
     * Stores tokens in the persistent_logins table.
     */
    @Bean
    fun persistentTokenRepository(): PersistentTokenRepository {
        val tokenRepository = JdbcTokenRepositoryImpl()
        tokenRepository.setDataSource(dataSource)
        return tokenRepository
    }

    @Bean
    @Throws(Exception::class)
    fun basicFilterChain(http: HttpSecurity): SecurityFilterChain =
            http.cors(Customizer.withDefaults())
            .addFilterBefore(ApiTokenAuthenticationFilter(apiTokenService), UsernamePasswordAuthenticationFilter::class.java)
            .csrf { csrf -> csrf
                // Personal access tokens (issue #180): a Bearer header is not sent ambiently by
                // browsers, so token requests carry no CSRF risk.
                .ignoringRequestMatchers(RequestMatcher { ApiTokenAuthenticationFilter.bearerToken(it) != null })
                .ignoringRequestMatchers(
                "/api/**",
                "/actuator/**",
                "/crawlConfigs/**",      // All crawl config actions
                "/emailAccounts/**",     // All email account actions
                "/oneDriveAccounts/**",  // All OneDrive account actions
                "/emailFolders/**",      // All email folder actions
                "/emailMirrors/**",      // IMAP mirror CRUD + dry-run (issue #22, #25)
                "/fSFiles/**",           // All file actions
                "/fSFolders/**",         // All folder actions
                "/contentChunks/**",     // All chunk actions
                "/nlp/**",               // NLP processing
                "/batch/**"              // Batch admin actions
            ) }
            .exceptionHandling { ex -> ex
                // A refused Bearer request gets a bare 403 with no error-page dispatch: rendering
                // the HTML error page would create an HTTP session (and Set-Cookie) for a token call.
                .defaultAccessDeniedHandlerFor(
                    AccessDeniedHandler { _, response, _ -> response.status = HttpServletResponse.SC_FORBIDDEN },
                    RequestMatcher { ApiTokenAuthenticationFilter.bearerToken(it) != null })
            }
            .authorizeHttpRequests { authorize -> authorize
                // Public endpoints - accessible without authentication
                .requestMatchers("/login", "/logout", "/error").permitAll()
                .requestMatchers("/css/**", "/js/**", "/images/**", "/webjars/**").permitAll()
                .requestMatchers("/actuator/health").permitAll()
                .requestMatchers("/api/remote-crawl/health").permitAll()
                // Token pages are for a signed-in human only (issue #180): a personal access token is
                // refused (403) on the token pages below, on minting (POST /api/tokens) and on
                // password/credential changes (SpringUserServiceImpl). It may still list and revoke
                // tokens (revoke is useful for incident response). The two page rules below are
                // listed before the broader /system/** rule so it is not shadowed; the admin
                // variant keeps the ADMIN requirement that /system/** would have applied.
                .requestMatchers("/profile/tokens/**").access(signedInHumanOnly)
                .requestMatchers("/system/tokens/**").access(
                    AuthorizationManagers.allOf(signedInHumanOnly, AuthorityAuthorizationManager.hasAuthority("ROLE_ADMIN")))
                // Admin-only endpoints
                // Role/user management API (issue #196): every write is admin-only, whether the
                // caller used basic auth or a token. Reads stay open to authenticated users.
                .requestMatchers(HttpMethod.GET, "/api/springRoles/**", "/api/springUsers/**").authenticated()
                .requestMatchers("/api/springRoles/**", "/api/springUsers/**").hasAuthority("ROLE_ADMIN")
                .requestMatchers("/springUsers/**").hasAuthority("ROLE_ADMIN")
                .requestMatchers("/springRoles/**").hasAuthority("ROLE_ADMIN")
                .requestMatchers("/system/**").hasAuthority("ROLE_ADMIN")
                .requestMatchers("/api/tokens/all").hasAuthority("ROLE_ADMIN")
                .requestMatchers("/actuator/**").hasAuthority("ROLE_ADMIN")
                // Everything else requires authentication
                .anyRequest().authenticated()
            }
            .formLogin { form -> form
                .loginPage("/login")
                .defaultSuccessUrl("/", true)
                .permitAll()
            }
            .rememberMe { remember -> remember
                .key(rememberMeKey)
                .userDetailsService(basicUserDetailsService)
                .tokenValiditySeconds(60 * 60 * 24 * rememberMeValidityDays)
                .rememberMeParameter("remember-me")
                .rememberMeCookieName(rememberMeCookieName)
                .alwaysRemember(alwaysRememberMe)
                .apply {
                    // Persistent token mode rotates tokens in DB (more secure).
                    // Stateless mode is more resilient in dev and avoids DB token races.
                    if (persistentRememberMe) {
                        tokenRepository(persistentTokenRepository())
                    }
                }
            }
            .logout { logout -> logout
                .logoutUrl("/logout")
                .logoutSuccessUrl("/login?logout")
                .invalidateHttpSession(true)
                .deleteCookies("JSESSIONID", "SESSION", "remember-me", rememberMeCookieName)
                .permitAll()
            }
            .httpBasic { basic -> basic.realmName("Spring Search Tempo") }
            .build()

}
