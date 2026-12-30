package com.adrian.entrascimsetup.scim;

import com.adrian.entrascimsetup.scim.ScimTokenService.GeneratedToken;
import java.util.List;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Lets the signed-in admin see what Entra has sent us. Like everything under /api, it needs a sign-in. */
@RestController
@RequestMapping("/api/scim")
class ScimInspectionController {

    private final ScimStore store;
    private final ScimTokenService tokens;

    ScimInspectionController(ScimStore store, ScimTokenService tokens) {
        this.store = store;
        this.tokens = tokens;
    }

    @GetMapping("/users")
    List<ScimUser> users() {
        return store.all();
    }

    @GetMapping("/events")
    List<ScimEvent> events() {
        return store.events();
    }

    /** Shows the new token this one time. The previous token stops working. */
    @PostMapping("/token/generate")
    ResponseEntity<GeneratedToken> generateToken() {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(tokens.generateAndActivate());
    }
}
