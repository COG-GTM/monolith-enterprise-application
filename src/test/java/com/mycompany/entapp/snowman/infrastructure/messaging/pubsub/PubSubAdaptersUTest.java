package com.mycompany.entapp.snowman.infrastructure.messaging.pubsub;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mycompany.entapp.snowman.infrastructure.messaging.dto.ClientDTO;
import com.mycompany.entapp.snowman.infrastructure.messaging.dto.EmployeeDTO;
import com.mycompany.entapp.snowman.infrastructure.messaging.dto.ProjectDTO;
import com.google.pubsub.v1.TopicName;
import org.junit.Before;
import org.junit.Test;

import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

public class PubSubAdaptersUTest {

    private PubSubTopicPublisher publisher;

    @Before
    public void setUp() {
        publisher = mock(PubSubTopicPublisher.class);
        when(publisher.publish(any(), anyMap())).thenReturn("1");
        when(publisher.getTopicName()).thenReturn(TopicName.of("p", "t"));
    }

    @Test
    public void payrollCarriesCorrelationIdAndPristineAttributes() {
        EmployeeDTO employee = new EmployeeDTO();
        employee.setId(7);
        new PubSubPayrollSystemAdapter(publisher).sendEmployeeInfo(employee);
        verify(publisher).publish(employee, Map.of("correlationId", "EmployeeId-7", "pristine", "true"));
    }

    @Test
    public void invoiceCarriesClientCorrelationId() {
        ClientDTO client = new ClientDTO();
        client.setClientId(3);
        new PubSubInvoiceSystemAdapter(publisher).sendProjectInfo(client);
        verify(publisher).publish(client, Map.of("correlationId", "ClientID-3"));
    }

    @Test
    public void notificationCarriesPayloadType() {
        ClientDTO client = new ClientDTO();
        new PubSubNotificationAdapter(publisher).broadcastUpdates(client);
        verify(publisher).publish(client, Map.of("payloadType", "ClientDTO"));
    }

    @Test
    public void payloadIsJsonWithIsoDates() throws Exception {
        ProjectDTO project = new ProjectDTO();
        project.setProjectId(11);
        project.setProjectTitle("Migration");
        project.setDateStarted(new Date(0L));
        EmployeeDTO employee = new EmployeeDTO();
        employee.setId(7);
        employee.setFirstName("Ada");
        employee.setProjectDTOList(List.of(project));

        JsonNode json = new ObjectMapper().readTree(PubSubTopicPublisher.toJson(employee));
        assertEquals(7, json.get("id").asInt());
        assertEquals("Ada", json.get("firstName").asText());
        assertEquals("1970-01-01T00:00:00.000+00:00", json.get("projectDTOList").get(0).get("dateStarted").asText());

        ClientDTO client = new ClientDTO();
        client.setClientId(3);
        client.setProjectDTOS(Set.of(project));
        json = new ObjectMapper().readTree(PubSubTopicPublisher.toJson(client));
        assertEquals(11, json.get("projectDTOS").get(0).get("projectId").asInt());
    }

    @Test
    public void databaseDatesUseTheSameIsoFormatAndRoundTrip() throws Exception {
        java.sql.Date loaded = java.sql.Date.valueOf("2024-01-15");
        ProjectDTO project = new ProjectDTO();
        project.setProjectId(11);
        project.setDateStarted(loaded);

        byte[] json = PubSubTopicPublisher.toJson(project);
        ProjectDTO decoded = new ObjectMapper().readValue(json, ProjectDTO.class);
        ProjectDTO inMemory = new ProjectDTO();
        inMemory.setProjectId(11);
        inMemory.setDateStarted(new Date(loaded.getTime()));
        assertEquals(new String(PubSubTopicPublisher.toJson(inMemory)), new String(json));
        assertEquals(loaded.getTime(), decoded.getDateStarted().getTime());
    }
}
