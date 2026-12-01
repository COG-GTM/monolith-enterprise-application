package com.mycompany.entapp.snowman.infrastructure.rest.endpoint;

import com.mycompany.entapp.snowman.domain.service.ClientService;
import com.mycompany.entapp.snowman.infrastructure.rest.security.IapIdentity;
import com.mycompany.entapp.snowman.infrastructure.rest.security.RequestBodyLimitFilter;
import com.mycompany.entapp.snowman.infrastructure.rest.security.UserIapInterceptor;
import jakarta.servlet.Filter;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import org.junit.Test;
import org.springframework.http.MediaType;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.net.ConnectException;
import java.sql.SQLException;
import java.sql.SQLTransientConnectionException;

import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

public class ClientRestEndpointUTest {

    private final ClientService service = mock(ClientService.class);
    private final ClientRestEndpoint endpoint = new ClientRestEndpoint();

    public ClientRestEndpointUTest() {
        ReflectionTestUtils.setField(endpoint, "clientService", service);
    }

    @Test
    public void clientJsonAboveTheConfiguredLimitIsRejectedBeforeDeserialization() throws Exception {
        String json = "{\"clientId\":1,\"clientName\":\"fixture\",\"projects\":[]}";
        var mvc = MockMvcBuilders.standaloneSetup(endpoint)
            .addFilters(new RequestBodyLimitFilter(json.length()))
            .addInterceptors(new RequestBodyLimitFilter.Enforce()).build();
        for (String path : new String[]{"/client/new", "/client/update"}) {
            mvc.perform(post(path).contentType(MediaType.APPLICATION_JSON)
                    .content("!" + " ".repeat(json.length())))
                .andExpect(status().isPayloadTooLarge());
        }
        verifyNoInteractions(service);

        for (String path : new String[]{"/client/new", "/client/update"}) {
            mvc.perform(post(path).contentType(MediaType.APPLICATION_JSON).content(json)).andExpect(status().isOk());
        }
        verify(service).createClient(argThat(client -> client.getId() == 1 && "fixture".equals(client.getClientName())));
        verify(service).updateClient(argThat(client -> client.getId() == 1 && "fixture".equals(client.getClientName())));
    }

    @Test
    public void unknownLengthJsonIsLimitedEvenOnRoutesThatDoNotBindJson() throws Exception {
        Filter unknownLength = (request, response, chain) ->
            chain.doFilter(new HttpServletRequestWrapper((HttpServletRequest) request) {
                @Override
                public long getContentLengthLong() {
                    return -1;
                }
            }, response);
        var mvc = MockMvcBuilders.standaloneSetup(endpoint, new ProjectRestEndpoint(), new EmployeeRestEndpoint())
            .addFilters(unknownLength, new RequestBodyLimitFilter(32))
            .addInterceptors(new RequestBodyLimitFilter.Enforce()).build();
        for (String path : new String[]{"/client/new", "/project/create", "/project/update",
                "/employee/create", "/employee/update"}) {
            mvc.perform(post(path).contentType("application/vnd.snowman+json").content("!" + " ".repeat(32)))
                .andExpect(status().isPayloadTooLarge());
        }
        verifyNoInteractions(service);
    }

    @Test
    public void clientWritesDoNotUseTheUserOwnershipInterceptor() throws Exception {
        var identity = mock(IapIdentity.class);
        var mvc = MockMvcBuilders.standaloneSetup(endpoint)
            .addFilters(new RequestBodyLimitFilter())
            .addInterceptors(new RequestBodyLimitFilter.RejectUnexpectedBody(),
                new UserIapInterceptor(identity), new RequestBodyLimitFilter.Enforce()).build();
        String json = "{\"clientId\":1,\"clientName\":\"fixture\",\"projects\":[]}";

        for (String path : new String[]{"/client/new", "/client/update"}) {
            mvc.perform(post(path).contentType(MediaType.APPLICATION_FORM_URLENCODED).content("clientId=1"))
                .andExpect(status().isUnsupportedMediaType());
        }
        mvc.perform(post("/client/1").contentType(MediaType.APPLICATION_JSON).content(json))
            .andExpect(status().isMethodNotAllowed());
        mvc.perform(delete("/client/1").contentType(MediaType.APPLICATION_JSON).content(json))
            .andExpect(status().isBadRequest()).andExpect(header().string("Connection", "close"));
        mvc.perform(delete("/client/1").header("Transfer-Encoding", "chunked"))
            .andExpect(status().isBadRequest()).andExpect(header().string("Connection", "close"));
        verifyNoInteractions(service, identity);

        mvc.perform(post("/client/new").contentType(MediaType.APPLICATION_JSON).content(json))
            .andExpect(status().isOk());
        mvc.perform(post("/client/update").contentType(MediaType.APPLICATION_JSON).content(json))
            .andExpect(status().isOk());
        mvc.perform(delete("/client/1")).andExpect(status().isOk());
        verify(service).createClient(argThat(client -> client.getId() == 1));
        verify(service).updateClient(argThat(client -> client.getId() == 1));
        verify(service).deleteClient(1);
        verifyNoInteractions(identity);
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
