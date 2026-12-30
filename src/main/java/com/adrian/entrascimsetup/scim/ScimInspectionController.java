package com.adrian.entrascimsetup.scim;

import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Lets the signed-in admin see what Entra has sent us. Like everything under /api, it needs a sign-in. */
@RestController
@RequestMapping("/api/scim")
class ScimInspectionController {

    private final ScimStore store;

    ScimInspectionController(ScimStore store) {
        this.store = store;
    }

    @GetMapping("/users")
    List<ScimUser> users() {
        return store.all();
    }

    @GetMapping("/events")
    List<ScimEvent> events() {
        return store.events();
    }
}
