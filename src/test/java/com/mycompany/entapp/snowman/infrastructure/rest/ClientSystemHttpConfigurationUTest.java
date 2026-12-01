package com.mycompany.entapp.snowman.infrastructure.rest;

import org.junit.Test;

import java.net.http.HttpClient;

import static org.junit.Assert.assertEquals;

public class ClientSystemHttpConfigurationUTest {

    @Test
    public void leavesRedirectHandlingToTheClientService() {
        assertEquals(HttpClient.Redirect.NEVER,
            new ClientSystemHttpConfiguration().clientSystemHttpClient(2000).followRedirects());
    }
}
