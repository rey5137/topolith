package io.github.rey5137.topolith.spring.test;

import java.net.URI;

import org.springframework.http.HttpMethod;

final class RecordingRedirects {
    static final int LIMIT = 10;
    private RecordingRedirects() { }

    static boolean follows(int status, URI location) {
        return location != null && (status == 301 || status == 302 || status == 303 || status == 307 || status == 308);
    }

    static URI target(URI current, URI location) {
        URI target = current.resolve(location);
        if (!("http".equalsIgnoreCase(target.getScheme()) || "https".equalsIgnoreCase(target.getScheme()))) {
            throw new IllegalArgumentException("Recording redirect requires an HTTP(S) destination");
        }
        return target;
    }

    static HttpMethod method(int status, HttpMethod current) {
        return status == 303 && current != HttpMethod.HEAD
                || (status == 301 || status == 302) && current == HttpMethod.POST ? HttpMethod.GET : current;
    }
}
