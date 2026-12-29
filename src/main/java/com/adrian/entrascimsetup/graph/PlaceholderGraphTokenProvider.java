package com.adrian.entrascimsetup.graph;

import org.springframework.stereotype.Component;

/** Lets the app start before sign-in exists. To be replaced by the real sign-in step. */
@Component
class PlaceholderGraphTokenProvider implements GraphTokenProvider {

    @Override
    public String getAccessToken() {
        throw new IllegalStateException("Microsoft sign-in is not implemented yet, so there is no Graph access token");
    }
}
