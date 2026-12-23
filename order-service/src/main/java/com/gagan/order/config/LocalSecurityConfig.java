package com.gagan.order.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.gagan.order.constant.OrderErrorCode;
import com.gagan.order.dto.ErrorResponse;
import com.gagan.order.security.LocalHeaderAuthenticationFilter;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.http.MediaType;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;

@Configuration
@EnableWebSecurity
@EnableMethodSecurity
@Profile("local")
public class LocalSecurityConfig {

    private final LocalHeaderAuthenticationFilter localHeaderAuthenticationFilter;
    private final ObjectMapper objectMapper;

    public LocalSecurityConfig(
            LocalHeaderAuthenticationFilter localHeaderAuthenticationFilter,
            ObjectMapper objectMapper
    ) {
        this.localHeaderAuthenticationFilter = localHeaderAuthenticationFilter;
        this.objectMapper = objectMapper;
    }

    @Bean
    public SecurityFilterChain localSecurityFilterChain(HttpSecurity http) throws Exception {
        return http
                .csrf(AbstractHttpConfigurer::disable)
                .httpBasic(AbstractHttpConfigurer::disable)
                .formLogin(AbstractHttpConfigurer::disable)
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .exceptionHandling(ex -> ex
                        .authenticationEntryPoint((req, res, authEx) -> {
                            res.setStatus(OrderErrorCode.UNAUTHORIZED.getHttpStatus().value());
                            res.setContentType(MediaType.APPLICATION_JSON_VALUE);
                            objectMapper.writeValue(res.getWriter(), ErrorResponse.of(
                                    OrderErrorCode.UNAUTHORIZED.getErrorCode(),
                                    "Local profile requires X-User-Id header"
                            ));
                        })
                        .accessDeniedHandler((req, res, accessEx) -> {
                            res.setStatus(OrderErrorCode.FORBIDDEN_ORDER_ACCESS.getHttpStatus().value());
                            res.setContentType(MediaType.APPLICATION_JSON_VALUE);
                            objectMapper.writeValue(res.getWriter(), ErrorResponse.of(
                                    OrderErrorCode.FORBIDDEN_ORDER_ACCESS.getErrorCode(),
                                    OrderErrorCode.FORBIDDEN_ORDER_ACCESS.getErrorMessage()
                            ));
                        })
                )
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers("/actuator/health").permitAll()
                        .anyRequest().authenticated()
                )
                .addFilterBefore(localHeaderAuthenticationFilter, UsernamePasswordAuthenticationFilter.class)
                .build();
    }
}