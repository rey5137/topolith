package io.github.rey5137.topolith.spring.boot.audiencefixture.other;

import io.github.rey5137.topolith.spring.boot.audiencefixture.other.api.OtherRoutes;
import org.springframework.stereotype.Service;

@Service
public class OtherService implements OtherRoutes {
    @Override
    public String call() { return "other"; }
}
