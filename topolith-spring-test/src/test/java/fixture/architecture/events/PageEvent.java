package fixture.architecture.events;

public record PageEvent(String id, org.springframework.data.domain.Page<String> items) {
}
