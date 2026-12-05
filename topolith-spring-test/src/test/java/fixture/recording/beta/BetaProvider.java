package fixture.recording.beta;

import fixture.recording.alpha.api.Alpha;
import fixture.recording.beta.api.Beta;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class BetaProvider implements Beta {
    private final ObjectProvider<Alpha> alpha;

    public BetaProvider(ObjectProvider<Alpha> alpha) { this.alpha = alpha; }

    @Override
    public String bounce() { return alpha.getObject().ping(); }
}
