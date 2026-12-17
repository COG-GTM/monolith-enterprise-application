/*
 * |-------------------------------------------------
 * | Copyright © 2018 Colin But. All rights reserved.
 * |-------------------------------------------------
 */
package com.mycompany.entapp.snowman.infrastructure.rest.endpoint;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mycompany.entapp.snowman.domain.model.User;
import com.mycompany.entapp.snowman.domain.service.UserService;
import com.mycompany.entapp.snowman.infrastructure.rest.resources.UserResource;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Mockito;
import org.mockito.runners.MockitoJUnitRunner;
import org.springframework.http.MediaType;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@RunWith(MockitoJUnitRunner.class)
public class UserRestEndpointJsonUTest {

    @Mock
    private UserService userService;

    @InjectMocks
    private UserRestEndpoint endpoint = new UserRestEndpoint();

    private MockMvc mockMvc;

    @Before
    public void setUp() {
        mockMvc = MockMvcBuilders.standaloneSetup(endpoint)
            .setMessageConverters(new MappingJackson2HttpMessageConverter())
            .build();
    }

    @Test
    public void getUserDoesNotReturnPassword() throws Exception {
        User user = new User();
        user.setUserId(2);
        user.setUsername("user-two");
        user.setPassword("S3cretPassw0rd");
        user.setEmail("user-two@example.com");
        user.setFirstname("First");
        user.setLastname("Last");
        Mockito.when(userService.findUser("2")).thenReturn(user);

        String response = mockMvc.perform(get("/user/2").accept(MediaType.APPLICATION_JSON))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString();

        JsonNode responseJson = new ObjectMapper().readTree(response);
        assertEquals("user-two", responseJson.path("username").asText());
        assertFalse(responseJson.has("password"));
        assertFalse(response.contains("S3cretPassw0rd"));
    }

    @Test
    public void passwordCanBeDeserializedButIsNotSerialized() throws Exception {
        ObjectMapper objectMapper = new ObjectMapper();
        UserResource userResource = objectMapper.readValue(
            "{\"username\":\"u\",\"password\":\"p\"}", UserResource.class);

        assertEquals("p", userResource.getPassword());

        userResource.setPassword("p");
        assertFalse(objectMapper.writeValueAsString(userResource).contains("\"password\""));
    }
}
