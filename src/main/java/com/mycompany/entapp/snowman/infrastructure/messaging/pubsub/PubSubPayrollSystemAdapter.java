package com.mycompany.entapp.snowman.infrastructure.messaging.pubsub;

import com.mycompany.entapp.snowman.infrastructure.messaging.MessagingProvider;
import com.mycompany.entapp.snowman.infrastructure.messaging.PayrollSystemPort;
import com.mycompany.entapp.snowman.infrastructure.messaging.dto.EmployeeDTO;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

import java.util.Map;

@Component
@Profile(MessagingProvider.PUBSUB_PROFILE)
public class PubSubPayrollSystemAdapter implements PayrollSystemPort {

    private static final Logger LOGGER = LoggerFactory.getLogger(PubSubPayrollSystemAdapter.class);

    private final PubSubTopicPublisher publisher;

    public PubSubPayrollSystemAdapter(@Qualifier("payrollPublisher") PubSubTopicPublisher publisher) {
        this.publisher = publisher;
    }

    @Override
    public void sendEmployeeInfo(EmployeeDTO employeeDTO) {
        String messageId = publisher.publish(employeeDTO, Map.of(
            "correlationId", "EmployeeId-" + employeeDTO.getId(),
            "pristine", "true"));
        LOGGER.info("Published employee {} to {} as message {}", employeeDTO.getId(), publisher.getTopicName(), messageId);
    }
}
