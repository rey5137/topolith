package fixture.recording.alpha.api;

import org.springframework.web.service.annotation.GetExchange;
import org.springframework.web.service.annotation.HttpExchange;

@HttpExchange("/alpha")
public interface Alpha {
    @GetExchange("/ping")
    String ping();

    @GetExchange("/beta")
    String callBeta();
}
