/*
 * |-------------------------------------------------
 * | Copyright © 2018 Colin But. All rights reserved.
 * |-------------------------------------------------
 */
package com.mycompany.entapp.snowman.infrastructure.rest.endpoint;

import com.mycompany.entapp.snowman.domain.model.Client;
import com.mycompany.entapp.snowman.domain.service.ClientService;
import com.mycompany.entapp.snowman.infrastructure.rest.mappers.ProjectResourceMapper;
import com.mycompany.entapp.snowman.infrastructure.rest.resources.ClientResource;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.Matchers;
import org.mockito.Mockito;
import org.powermock.api.mockito.PowerMockito;
import org.powermock.core.classloader.annotations.PrepareForTest;
import org.powermock.modules.junit4.PowerMockRunner;
import org.springframework.http.MediaType;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.validation.beanvalidation.LocalValidatorFactoryBean;

import static org.junit.Assert.assertEquals;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.setup.MockMvcBuilders.standaloneSetup;

@RunWith(PowerMockRunner.class)
@PrepareForTest(ProjectResourceMapper.class)
public class ClientRestEndpointUTest {

    private ClientService clientService;
    private LocalValidatorFactoryBean validator;
    private MockMvc mockMvc;

    @Before
    public void setUp() {
        clientService = Mockito.mock(ClientService.class);
        ClientRestEndpoint endpoint = new ClientRestEndpoint();
        ReflectionTestUtils.setField(endpoint, "clientService", clientService);

        validator = new LocalValidatorFactoryBean();
        validator.afterPropertiesSet();
        mockMvc = standaloneSetup(endpoint).setValidator(validator).build();
    }

    @After
    public void tearDown() {
        validator.close();
    }

    @Test
    public void rejectsTooManyProjectsOnCreateBeforeMapping() throws Exception {
        PowerMockito.mockStatic(ProjectResourceMapper.class);

        mockMvc.perform(post("/client/new")
                .contentType(MediaType.APPLICATION_JSON)
                .content(clientJson(ClientResource.MAX_PROJECTS + 1)))
            .andExpect(status().isBadRequest());

        PowerMockito.verifyStatic(ProjectResourceMapper.class, Mockito.never());
        ProjectResourceMapper.mapToProjects(Matchers.anyList());
        Mockito.verifyZeroInteractions(clientService);
    }

    @Test
    public void rejectsTooManyProjectsOnUpdateBeforeServiceCall() throws Exception {
        PowerMockito.mockStatic(ProjectResourceMapper.class);

        mockMvc.perform(post("/client/update")
                .contentType(MediaType.APPLICATION_JSON)
                .content(clientJson(ClientResource.MAX_PROJECTS + 1)))
            .andExpect(status().isBadRequest());

        PowerMockito.verifyStatic(ProjectResourceMapper.class, Mockito.never());
        ProjectResourceMapper.mapToProjects(Matchers.anyList());
        Mockito.verifyZeroInteractions(clientService);
    }

    @Test
    public void createsClientWithMaximumNumberOfProjects() throws Exception {
        mockMvc.perform(post("/client/new")
                .contentType(MediaType.APPLICATION_JSON)
                .content(clientJson(ClientResource.MAX_PROJECTS)))
            .andExpect(status().isOk());

        Mockito.verify(clientService, Mockito.times(1)).createClient(Matchers.any(Client.class));
    }

    private String clientJson(int projectCount) {
        StringBuilder json = new StringBuilder("{\"clientName\":\"client\",\"projects\":[");
        for (int i = 0; i < projectCount; i++) {
            if (i > 0) {
                json.append(',');
            }
            json.append("{\"title\":\"").append(collidingTitle(i)).append("\"}");
        }
        return json.append("]}").toString();
    }

    private String collidingTitle(int value) {
        StringBuilder title = new StringBuilder();
        for (int bit = 0; bit < 7; bit++) {
            title.append((value & (1 << bit)) == 0 ? "Aa" : "BB");
        }
        return title.toString();
    }
}
