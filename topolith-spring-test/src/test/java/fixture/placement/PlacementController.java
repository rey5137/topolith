package fixture.placement;

import io.github.rey5137.topolith.contract.Audience;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@Audience("mobile")
public class PlacementController {
    @GetMapping("/placement")
    public String get() { return "placement"; }
}
