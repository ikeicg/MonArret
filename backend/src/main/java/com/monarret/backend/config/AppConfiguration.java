package com.monarret.backend.config;

import java.net.http.HttpClient;
import java.time.Clock;
import java.time.ZoneId;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

@Configuration
@EnableConfigurationProperties(PollProperties.class)
public class AppConfiguration {

    // STM's published schedule address answers with a redirect to where the file currently is.
    // NORMAL follows redirects, except from https to http.
    @Bean
    public RestClient createRestClient() {
        HttpClient httpClient = HttpClient.newBuilder()
                .followRedirects(HttpClient.Redirect.NORMAL)
                .build();

        return RestClient.builder()
                .requestFactory(new JdkClientHttpRequestFactory(httpClient))
                .build();
    }

    @Bean
    public Clock applicationClock() {
        return Clock.system(ZoneId.of("America/Montreal"));
    }
}
