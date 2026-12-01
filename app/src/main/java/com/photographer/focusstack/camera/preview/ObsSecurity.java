package com.photographer.focusstack.camera.preview;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.http.server.ServletServerHttpRequest;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.HttpStatusEntryPoint;
import org.springframework.security.web.authentication.LoginUrlAuthenticationEntryPoint;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.security.web.csrf.CsrfFilter;
import org.springframework.security.web.csrf.HttpSessionCsrfTokenRepository;
import org.springframework.security.web.savedrequest.HttpSessionRequestCache;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.WebUtils;

import java.io.IOException;

@Configuration
public class ObsSecurity {
    private static final String CONTEXT = ObsSecurity.class.getName() + ".CONTEXT";

    @Bean @Order(4)
    SecurityFilterChain obsFilterChain(HttpSecurity http) throws Exception {
        var context = new HttpSessionSecurityContextRepository();
        context.setSpringSecurityContextKey(CONTEXT);
        var csrf = new HttpSessionCsrfTokenRepository();
        csrf.setSessionAttributeName(ObsSecurity.class.getName() + ".CSRF");
        var page = PathPatternRequestMatcher.pathPattern("/obs");
        var cache = new HttpSessionRequestCache();
        cache.setSessionAttrName(ObsSecurity.class.getName() + ".PAGE");
        cache.setMatchingRequestParameterName(null);
        cache.setRequestMatcher(request -> "GET".equals(request.getMethod()) && page.matches(request));
        var login = new LoginUrlAuthenticationEntryPoint("/obs/login");
        var unauthorized = new HttpStatusEntryPoint(HttpStatus.UNAUTHORIZED);
        return http.securityMatcher("/obs", "/obs/**")
                .securityContext(c -> c.securityContextRepository(context))
                .requestCache(c -> c.requestCache(cache))
                .csrf(c -> c.csrfTokenRepository(csrf))
                .addFilterBefore(new SameOrigin(), CsrfFilter.class)
                .authorizeHttpRequests(a -> a.requestMatchers("/obs/login").permitAll().anyRequest().authenticated())
                .exceptionHandling(e -> e.authenticationEntryPoint((req,res,ex) -> {
                    if (page.matches(req)) login.commence(req,res,ex);
                    else unauthorized.commence(req,res,ex);
                }))
                .formLogin(f -> f.loginPage("/obs/login").defaultSuccessUrl("/obs", false)
                        .failureUrl("/obs/login?error"))
                .logout(l -> l.logoutUrl("/obs/logout").invalidateHttpSession(false)
                        .addLogoutHandler((req,res,auth) -> {
                            var session = req.getSession(false);
                            if (session != null) session.removeAttribute(CONTEXT);
                        }).logoutSuccessUrl("/obs/login"))
                .build();
    }

    @Bean @Order(5)
    SecurityFilterChain guidedFrames(HttpSecurity http) throws Exception {
        return http.securityMatcher("/api/v1/cameras/*/preview")
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(a -> a.anyRequest().authenticated())
                .httpBasic(Customizer.withDefaults())
                .addFilterBefore(new SameOrigin(), CsrfFilter.class)
                .csrf(c -> c.ignoringRequestMatchers(
                        request -> "XMLHttpRequest".equals(request.getHeader("X-Requested-With"))))
                .build();
    }

    private static final class SameOrigin extends OncePerRequestFilter {
        @Override protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                FilterChain chain) throws IOException, ServletException {
            if (!WebUtils.isSameOrigin(new ServletServerHttpRequest(request))) {
                response.sendError(HttpServletResponse.SC_FORBIDDEN);
                return;
            }
            chain.doFilter(request, response);
        }
    }
}
