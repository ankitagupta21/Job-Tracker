package com.jobtracker.backend.privacy;

import com.google.api.client.googleapis.GoogleUtils;
import com.google.api.client.http.javanet.ConnectionFactory;
import com.google.api.client.http.javanet.NetHttpTransport;
import org.springframework.http.client.ClientHttpRequestInterceptor;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestTemplate;

import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.URISyntaxException;
import java.net.URL;
import java.security.GeneralSecurityException;
import java.time.Duration;

/**
 * Builds the app's HTTP clients so that every request is checked by {@link EgressPolicy}
 * before a connection is opened. These are the only places network clients are created
 * (enforced by NetworkAccessArchTest).
 */
public final class EgressCheckedHttp {

    private EgressCheckedHttp() {
    }

    /** HTTP transport for the Google (Gmail / OAuth) client library, trusting Google's certificates. */
    public static NetHttpTransport googleTransport(EgressPolicy policy) throws GeneralSecurityException, IOException {
        ConnectionFactory checked = url -> {
            policy.check(toUri(url));
            return (HttpURLConnection) url.openConnection();
        };
        return new NetHttpTransport.Builder()
                .trustCertificates(GoogleUtils.getCertificateTrustStore())
                .setConnectionFactory(checked)
                .build();
    }

    /** RestTemplate whose every request is checked before it is sent. */
    public static RestTemplate restTemplate(EgressPolicy policy, Duration connectTimeout, Duration readTimeout) {
        var factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(connectTimeout);
        factory.setReadTimeout(readTimeout);
        RestTemplate restTemplate = new RestTemplate(factory);
        ClientHttpRequestInterceptor check = (request, body, execution) -> {
            policy.check(request.getURI());
            return execution.execute(request, body);
        };
        restTemplate.getInterceptors().add(check);
        return restTemplate;
    }

    private static java.net.URI toUri(URL url) throws BlockedEgressException {
        try {
            return url.toURI();
        } catch (URISyntaxException e) {
            throw new BlockedEgressException("Outgoing connection blocked: malformed URL");
        }
    }
}
