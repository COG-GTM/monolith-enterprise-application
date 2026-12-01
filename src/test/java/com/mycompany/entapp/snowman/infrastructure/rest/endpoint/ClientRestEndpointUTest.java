package com.mycompany.entapp.snowman.infrastructure.rest.endpoint;

import com.mycompany.entapp.snowman.domain.service.ClientService;
import org.junit.Test;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.net.ConnectException;
import java.sql.SQLException;
import java.sql.SQLTransientConnectionException;

import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

public class ClientRestEndpointUTest {

    private final ClientService service = mock(ClientService.class);
    private final ClientRestEndpoint endpoint = new ClientRestEndpoint();

    public ClientRestEndpointUTest() {
        ReflectionTestUtils.setField(endpoint, "clientService", service);
    }

    @Test
    public void mysqlExecutionTimeLimitReturns503() throws Exception {
        expect503(new SQLException("Maximum statement execution time exceeded", "HY000", 3024));
    }

    @Test
    public void poolTimeoutWithNestedConnectionRefusalReturns503() throws Exception {
        expect503(new SQLTransientConnectionException("Connection is not available",
            new SQLException("Communications link failure", new ConnectException("Connection refused"))));
    }

    @Test
    public void unrelatedSqlFailureIsNotMappedTo503() {
        var failure = new IllegalStateException(new SQLException("Missing table", "42S02", 1146));
        when(service.getClient(1)).thenThrow(failure);
        assertSame(failure, assertThrows(IllegalStateException.class, () -> endpoint.getClientInfo(1)));
    }

    private void expect503(SQLException failure) throws Exception {
        when(service.getClient(1)).thenThrow(new IllegalStateException(failure));
        MockMvcBuilders.standaloneSetup(endpoint).build().perform(get("/client/1"))
            .andExpect(status().isServiceUnavailable());
    }
}
