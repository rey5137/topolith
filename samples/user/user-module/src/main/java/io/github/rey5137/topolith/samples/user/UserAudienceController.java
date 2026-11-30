package io.github.rey5137.topolith.samples.user;

import io.github.rey5137.topolith.contract.Audience;
import io.github.rey5137.topolith.contract.ModuleUnavailableException;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

// snippet:start user-audience
/** Echoes the incoming token so the sample can demonstrate gateway pass-through. */
@RestController
@Audience({"mobile", "partner"})
public class UserAudienceController {
    @GetMapping("/token")
    public String token(@RequestHeader("Authorization") String authorization) {
        return authorization;
    }

    @ExceptionHandler(ModuleUnavailableException.class)
    public ResponseEntity<Void> unavailable() {
        return ResponseEntity.status(503).build();
    }
}
// snippet:end user-audience
