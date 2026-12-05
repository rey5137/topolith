package fixture.recording.alpha;

import fixture.recording.alpha.api.Alpha;
import fixture.recording.beta.api.Beta;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class AlphaProvider implements Alpha {
    private final ObjectProvider<Beta> beta;

    public AlphaProvider(ObjectProvider<Beta> beta) { this.beta = beta; }

    @Override
    public String ping() { return Boolean.toString(TransactionSynchronizationManager.isActualTransactionActive()); }

    @Override
    public String callBeta() { return beta.getObject().bounce(); }
}
