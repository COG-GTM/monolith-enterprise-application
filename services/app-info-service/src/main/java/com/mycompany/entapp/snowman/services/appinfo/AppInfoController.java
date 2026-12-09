package com.mycompany.entapp.snowman.services.appinfo;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
class AppInfoController {
    private final AppInfoSnapshot snapshot;

    AppInfoController(AppInfoSnapshot snapshot) {
        this.snapshot = snapshot;
    }

    @GetMapping("/app/info")
    AppInfo getAppInfo() {
        return snapshot.singleEntry()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR));
    }
}
