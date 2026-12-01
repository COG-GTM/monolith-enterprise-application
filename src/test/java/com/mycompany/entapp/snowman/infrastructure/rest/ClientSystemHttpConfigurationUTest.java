package com.mycompany.entapp.snowman.infrastructure.rest;

import org.junit.Test;

import java.net.http.HttpClient;

import static org.junit.Assert.assertEquals;

public class ClientSystemHttpConfigurationUTest {

    @Test
    public void followsRedirectsWithoutAllowingHttpsDowngrades() {
        assertEquals(HttpClient.Redirect.NORMAL,
            new ClientSystemHttpConfiguration().clientSystemHttpClient(2000).followRedirects());
    }
}
