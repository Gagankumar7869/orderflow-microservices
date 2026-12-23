package com.gagan.order.client;

import org.springframework.http.HttpRequest;
import org.springframework.http.client.ClientHttpRequestExecution;
import org.springframework.http.client.ClientHttpRequestInterceptor;
import org.springframework.http.client.ClientHttpResponse;
import org.springframework.util.StringUtils;

import java.io.IOException;

public class CatalogInternalAuthInterceptor implements ClientHttpRequestInterceptor {

    public static final String INTERNAL_KEY_HEADER = "X-Internal-Service-Key";
    public static final String INTERNAL_SERVICE_NAME_HEADER = "X-Internal-Service-Name";

    private final String serviceName;
    private final String internalServiceKey;

    public CatalogInternalAuthInterceptor(String serviceName, String internalServiceKey) {
        this.serviceName = serviceName;
        this.internalServiceKey = internalServiceKey;
    }

    @Override
    public ClientHttpResponse intercept(
            HttpRequest request,
            byte[] body,
            ClientHttpRequestExecution execution) throws IOException {

        if (StringUtils.hasText(internalServiceKey)) {
            request.getHeaders().set(INTERNAL_KEY_HEADER, internalServiceKey);
            request.getHeaders().set(INTERNAL_SERVICE_NAME_HEADER, serviceName);
        }
        return execution.execute(request, body);
    }
}