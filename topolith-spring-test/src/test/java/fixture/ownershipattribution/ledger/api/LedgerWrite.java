package fixture.ownershipattribution.ledger.api;

import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.service.annotation.HttpExchange;
import org.springframework.web.service.annotation.PostExchange;

@HttpExchange("/writes")
public interface LedgerWrite {
    @PostExchange("/{id}")
    int write(@PathVariable("id") long id, @RequestParam("crossOwner") boolean crossOwner);

    @PostExchange("/route/{id}")
    int routed(@PathVariable("id") long id);

    @PostExchange("/observed/{id}")
    int observed(@PathVariable("id") long id);
}
