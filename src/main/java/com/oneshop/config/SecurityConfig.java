package com.oneshop.config;

import com.oneshop.security.jwt.JwtAuthenticationFilter;
import com.oneshop.security.jwt.JwtCookieService;
import com.oneshop.security.jwt.JwtService;
import com.oneshop.security.service.CustomUserDetailsService;
import jakarta.servlet.DispatcherType;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.config.annotation.authentication.configuration.AuthenticationConfiguration;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.HttpStatusEntryPoint;
import org.springframework.security.web.authentication.LoginUrlAuthenticationEntryPoint;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.security.web.authentication.session.NullAuthenticatedSessionStrategy;
import org.springframework.security.web.csrf.CookieCsrfTokenRepository;
import org.springframework.security.web.header.writers.ReferrerPolicyHeaderWriter;
import org.springframework.security.web.util.matcher.AnyRequestMatcher;
import org.springframework.security.web.util.matcher.RequestMatcher;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;

/**
 * Stateless security: every request is authenticated from a JWT, either from the
 * {@code Authorization: Bearer} header (API) or from an HttpOnly cookie (Thymeleaf pages).
 */
@Configuration
@EnableWebSecurity
@EnableMethodSecurity
public class SecurityConfig {

    private static final String[] PUBLIC_PATHS = {
            // catalog, Store Finder and the choice of the Store being browsed are open to guests (Roadmap V2 5)
            "/", "/login", "/register", "/forgot-password/**", "/forgot-password", "/products/**", "/stores/**", "/image-credits", "/health", "/error",
            "/css/**", "/js/**", "/images/**", "/vendor/**", "/favicon.ico",
            "/api/auth/**",
            // payOS server-to-server webhook: no login, authenticated by its HMAC signature (verified before any processing)
            "/api/payments/payos/webhook"
    };

    /**
     * Pages still use inline scripts/styles/handlers, so 'unsafe-inline' stays for script and style; the policy
     * still blocks framing, plugins, foreign form targets, base-tag hijacking and scripts from any host except
     * the Bootstrap CDN. {@code form-action} lists the payOS checkout host because paying is a form POST that the
     * server answers with a redirect to it (browsers enforce form-action on redirects too).
     */
    static final String CONTENT_SECURITY_POLICY = "default-src 'self'; "
            + "script-src 'self' 'unsafe-inline' https://cdn.jsdelivr.net; "
            + "style-src 'self' 'unsafe-inline' https://cdn.jsdelivr.net; "
            + "font-src 'self' data: https://cdn.jsdelivr.net; "
            + "img-src 'self' data: https:; "
            + "connect-src 'self'; "
            + "object-src 'none'; "
            + "base-uri 'self'; "
            + "form-action 'self' https://pay.payos.vn; "
            + "frame-ancestors 'none'";

    @Bean
    public PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }

    @Bean
    public AuthenticationManager authenticationManager(AuthenticationConfiguration configuration) throws Exception {
        return configuration.getAuthenticationManager();
    }

    @Bean
    public SecurityFilterChain securityFilterChain(HttpSecurity http, JwtService jwtService,
                                                   JwtCookieService cookieService,
                                                   CustomUserDetailsService userDetailsService) throws Exception {
        PathPatternRequestMatcher.Builder paths = PathPatternRequestMatcher.withDefaults();
        RequestMatcher paymentForms = paths.matcher("/orders/**");
        RequestMatcher warehouseForms = paths.matcher("/warehouse/**");
        RequestMatcher storeForms = paths.matcher("/store/**");
        RequestMatcher staffForms = paths.matcher("/staff/**");
        RequestMatcher csForms = paths.matcher("/cs/**");
        RequestMatcher adminPaymentForms = paths.matcher("/admin/payments/**");
        RequestMatcher customerReviewForms = paths.matcher("/reviews/**");
        RequestMatcher adminReviewForms = paths.matcher("/admin/reviews/**");
        RequestMatcher adminOrderForms = paths.matcher("/admin/orders/**");
        RequestMatcher shippingWebhook = paths.matcher(HttpMethod.POST, "/api/shipping/{carrier}/webhook");
        // Bearer API requests need no CSRF token; protected form workflows require it.
        RequestMatcher bearerRequest = request -> {
            String header = request.getHeader(HttpHeaders.AUTHORIZATION);
            // Protected form workflows require CSRF even if a Bearer header is also supplied.
            // Match parsed paths like Spring MVC, including percent-encoded segment characters.
            return header != null && header.startsWith("Bearer ") && !paymentForms.matches(request)
                    && !warehouseForms.matches(request) && !storeForms.matches(request) && !staffForms.matches(request)
                    && !adminPaymentForms.matches(request) && !customerReviewForms.matches(request)
                    && !adminReviewForms.matches(request) && !adminOrderForms.matches(request) && !csForms.matches(request);
        };

        http
                .csrf(csrf -> csrf
                        .csrfTokenRepository(CookieCsrfTokenRepository.withHttpOnlyFalse())
                        // Without an HTTP session every JWT request looks like a fresh login to Spring Security,
                        // whose default reaction is to replace the CSRF token. That replaced it on every page view,
                        // so a form on a page opened earlier (another tab, the Back button) was refused with 403.
                        // The token is still required and checked on every write, and cleared on logout.
                        .sessionAuthenticationStrategy(new NullAuthenticatedSessionStrategy())
                        .ignoringRequestMatchers(bearerRequest, paths.matcher("/api/auth/**"),
                                paths.matcher("/api/payments/payos/webhook"), shippingWebhook))
                .headers(headers -> headers
                        .contentSecurityPolicy(csp -> csp.policyDirectives(CONTENT_SECURITY_POLICY))
                        .referrerPolicy(referrer -> referrer.policy(ReferrerPolicyHeaderWriter.ReferrerPolicy.STRICT_ORIGIN_WHEN_CROSS_ORIGIN))
                        .permissionsPolicyHeader(permissions -> permissions
                                .policy("camera=(), microphone=(), geolocation=(), payment=(), usb=()")))
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .formLogin(AbstractHttpConfigurer::disable)
                .httpBasic(AbstractHttpConfigurer::disable)
                .logout(logout -> logout
                        .logoutUrl("/logout")
                        .deleteCookies(cookieService.cookieName())
                        .logoutSuccessUrl("/login?logout"))
                .authorizeHttpRequests(auth -> auth
                        // SiteMesh forwards to the decorator internally; the original request was already authorized
                        .dispatcherTypeMatchers(DispatcherType.FORWARD).permitAll()
                        .requestMatchers(PUBLIC_PATHS).permitAll()
                        .requestMatchers(shippingWebhook).permitAll()
                        // ...but nobody may request the decorator directly
                        .requestMatchers("/decorators/**").denyAll()
                        // Admin: chain-wide management
                        .requestMatchers("/admin/**", "/api/admin/**").hasRole("ADMIN")
                        // Only warehouse managers approve transfers, including requests from stores.
                        .requestMatchers(HttpMethod.POST, "/warehouse/transfers", "/warehouse/transfers/*/approve",
                                "/warehouse/transfers/*/cancel", "/warehouse/transfers/thresholds")
                        .hasRole("WAREHOUSE_MANAGER")
                        .requestMatchers(HttpMethod.POST, "/warehouse/transfers/*/ship",
                                "/warehouse/transfers/*/receive")
                        .hasAnyRole("WAREHOUSE_MANAGER", "WAREHOUSE_STAFF")
                        .requestMatchers(HttpMethod.GET, "/warehouse/transfers", "/warehouse/transfers/**")
                        .hasAnyRole("WAREHOUSE_MANAGER", "WAREHOUSE_STAFF")
                        .requestMatchers(HttpMethod.POST, "/store/transfers/*/approve").denyAll()
                        .requestMatchers(HttpMethod.POST, "/store/transfers",
                                "/store/transfers/*/cancel", "/store/transfers/thresholds")
                        .hasRole("STORE_MANAGER")
                        .requestMatchers(HttpMethod.POST, "/store/transfers/*/ship",
                                "/store/transfers/*/receive")
                        .hasRole("STORE_MANAGER")
                        .requestMatchers(HttpMethod.GET, "/store/transfers", "/store/transfers/**")
                        .hasAnyRole("STORE_MANAGER", "STORE_STAFF")
                        // Warehouse: WAREHOUSE_MANAGER / WAREHOUSE_STAFF (delivery fulfillments, returns, stock)
                        .requestMatchers("/warehouse/**", "/api/warehouse/**")
                        .hasAnyRole("WAREHOUSE_MANAGER", "WAREHOUSE_STAFF")
                        // Store: STORE_MANAGER / STORE_STAFF (pickup fulfillments, branch stock view, legacy orders)
                        .requestMatchers("/store/**", "/api/store/**")
                        .hasAnyRole("STORE_MANAGER", "STORE_STAFF")
                        // Legacy /staff/** forward-compatibility alias: any of the four branch staff roles
                        .requestMatchers("/staff/**", "/api/staff/**")
                        .hasAnyRole("WAREHOUSE_MANAGER", "WAREHOUSE_STAFF", "STORE_MANAGER", "STORE_STAFF")
                        // Customer support works across stores, without a staff assignment.
                        .requestMatchers("/cs/**", "/api/cs/**").hasRole("CS_AGENT")
                        .requestMatchers("/account/**").authenticated()
                        // Client: the cart belongs to a customer account (USER 1--1 CART), and only a customer
                        // can turn it into orders or review what was delivered
                        .requestMatchers("/cart/**", "/checkout/**", "/orders/**", "/reviews/**").hasRole("CUSTOMER")
                        .anyRequest().authenticated())
                .exceptionHandling(ex -> ex
                        .defaultAuthenticationEntryPointFor(new HttpStatusEntryPoint(HttpStatus.UNAUTHORIZED),
                                paths.matcher("/api/**"))
                        .defaultAuthenticationEntryPointFor(new LoginUrlAuthenticationEntryPoint("/login"),
                                AnyRequestMatcher.INSTANCE))
                .addFilterBefore(new JwtAuthenticationFilter(jwtService, cookieService, userDetailsService),
                        UsernamePasswordAuthenticationFilter.class);

        return http.build();
    }
}
