package fixture.invoice;

import fixture.invoice.api.Invoices;
import org.springframework.context.annotation.Bean;

public class InterfaceInvoicesFactory {
    @Bean
    public Invoices invoices() { return new InvoicesImpl(); }
}
