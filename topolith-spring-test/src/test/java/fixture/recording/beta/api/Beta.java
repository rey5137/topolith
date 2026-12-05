package fixture.recording.beta.api;

import org.springframework.web.service.annotation.GetExchange;
import org.springframework.web.service.annotation.HttpExchange;

@HttpExchange("/beta")
public interface Beta {
    @GetExchange("/bounce")
    String bounce();
}
