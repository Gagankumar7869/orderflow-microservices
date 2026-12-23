

package com.gagan.order.config;

import com.gagan.order.client.CatalogInternalAuthInterceptor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.util.StringUtils;
import org.springframework.web.client.RestClient;

import java.time.Duration;

@Configuration
public class CatalogClientConfig {

    @Bean
    public RestClient catalogRestClient(
            @Value("${catalog.service.url}") String catalogServiceUrl,
            @Value("${catalog.service.connect-timeout-ms:2000}") int connectTimeoutMs,
            @Value("${catalog.service.read-timeout-ms:5000}") int readTimeoutMs,
            @Value("${spring.application.name:order-service}") String serviceName,
            @Value("${catalog.service.internal-key:}") String internalServiceKey,
            Environment environment) {

        boolean nonProdProfile = environment.acceptsProfiles(Profiles.of("local", "test"));
        if (!nonProdProfile && !StringUtils.hasText(internalServiceKey)) {
            throw new IllegalStateException(
                    "INTERNAL_SERVICE_KEY (catalog.service.internal-key) must be configured outside local/test profiles"
            );
        }

        SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
        requestFactory.setConnectTimeout(Duration.ofMillis(connectTimeoutMs));
        requestFactory.setReadTimeout(Duration.ofMillis(readTimeoutMs));

        return RestClient.builder()
                .baseUrl(catalogServiceUrl)
                .requestFactory(requestFactory)
                .requestInterceptor(new CatalogInternalAuthInterceptor(serviceName, internalServiceKey))
                .build();
    }
}