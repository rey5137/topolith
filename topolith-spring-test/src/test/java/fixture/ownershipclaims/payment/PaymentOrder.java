package fixture.ownershipclaims.payment;

import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

@Entity
@Table(schema = "public", name = "orders")
public class PaymentOrder {
    @Id private long id;
}
