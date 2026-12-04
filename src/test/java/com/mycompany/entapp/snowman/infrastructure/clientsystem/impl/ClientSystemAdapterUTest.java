/*
 * |-------------------------------------------------
 * | Copyright © 2018 Colin But. All rights reserved.
 * |-------------------------------------------------
 */
package com.mycompany.entapp.snowman.infrastructure.clientsystem.impl;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.runners.MockitoJUnitRunner;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.client.HttpServerErrorException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.UnknownHttpStatusCodeException;
import org.springframework.web.client.RestTemplate;

import java.net.SocketTimeoutException;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.mockito.Matchers.anyString;
import static org.mockito.Matchers.eq;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@RunWith(MockitoJUnitRunner.class)
public class ClientSystemAdapterUTest {

    @Mock
    private RestTemplate restTemplate;

    @InjectMocks
    private ClientSystemAdapter clientSystemAdapter;

    @Test
    public void testGetClientProjectsReturnsBodyOnOk() {
        when(restTemplate.getForEntity(anyString(), eq(String.class), eq(7)))
            .thenReturn(new ResponseEntity<>("{\"project\":{}}", HttpStatus.OK));

        assertEquals("{\"project\":{}}", clientSystemAdapter.getClientProjects(7));
    }

    @Test
    public void testGetClientProjectsReturnsNullWithoutRetryOnTimeout() {
        when(restTemplate.getForEntity(anyString(), eq(String.class), eq(7)))
            .thenThrow(new ResourceAccessException("Read timed out", new SocketTimeoutException("Read timed out")));

        assertNull(clientSystemAdapter.getClientProjects(7));
        verify(restTemplate, times(1)).getForEntity(anyString(), eq(String.class), eq(7));
    }

    @Test
    public void testGetClientProjectsReturnsNullOnTimeoutWhileReadingBody() {
        when(restTemplate.getForEntity(anyString(), eq(String.class), eq(7)))
            .thenThrow(new RestClientException("Error while extracting response", new SocketTimeoutException("Read timed out")));

        assertNull(clientSystemAdapter.getClientProjects(7));
    }

    @Test
    public void testGetClientProjectsReturnsNullOnTimeoutDuringRetry() {
        when(restTemplate.getForEntity(anyString(), eq(String.class), eq(7)))
            .thenReturn(new ResponseEntity<String>(HttpStatus.NO_CONTENT))
            .thenThrow(new ResourceAccessException("Read timed out", new SocketTimeoutException("Read timed out")));

        assertNull(clientSystemAdapter.getClientProjects(7));
        verify(restTemplate, times(2)).getForEntity(anyString(), eq(String.class), eq(7));
    }

    @Test(expected = HttpServerErrorException.class)
    public void testGetClientProjectsStillPropagatesHttpErrors() {
        when(restTemplate.getForEntity(anyString(), eq(String.class), eq(7)))
            .thenThrow(new HttpServerErrorException(HttpStatus.INTERNAL_SERVER_ERROR));

        clientSystemAdapter.getClientProjects(7);
    }

    @Test(expected = UnknownHttpStatusCodeException.class)
    public void testGetClientProjectsStillPropagatesUnknownHttpStatus() {
        when(restTemplate.getForEntity(anyString(), eq(String.class), eq(7)))
            .thenThrow(new UnknownHttpStatusCodeException(599, "", null, null, null));

        clientSystemAdapter.getClientProjects(7);
    }
}
