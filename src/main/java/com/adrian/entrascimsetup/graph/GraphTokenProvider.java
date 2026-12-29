package com.adrian.entrascimsetup.graph;

/** Supplies the access token for Microsoft Graph calls, so the client does not care how sign-in works. */
@FunctionalInterface
public interface GraphTokenProvider {

    /** @return the raw access token, without the "Bearer " part */
    String getAccessToken();
}
