package com.mycompany.entapp.snowman.infrastructure.messaging.dual;

import com.mycompany.entapp.snowman.infrastructure.messaging.MessagingProvider;
import com.mycompany.entapp.snowman.infrastructure.messaging.PayrollSystemPort;
import com.mycompany.entapp.snowman.infrastructure.messaging.adapter.PayrollSystemAdapter;
import com.mycompany.entapp.snowman.infrastructure.messaging.dto.EmployeeDTO;
import com.mycompany.entapp.snowman.infrastructure.messaging.pubsub.PubSubPayrollSystemAdapter;
import org.springframework.context.annotation.Primary;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

/**
 * Rollback-window adapter: ActiveMQ consumers stay authoritative, Pub/Sub receives a copy.
 * A JMS failure propagates and skips Pub/Sub; a Pub/Sub failure is recorded by {@link DualPublishOutcomes}
 * and never fails the caller, so a retry cannot duplicate the JMS message.
 */
@Component
@Primary
@Profile(MessagingProvider.BOTH_PROFILE)
public class DualPayrollSystemAdapter implements PayrollSystemPort {

    private final PayrollSystemAdapter jms;
    private final PubSubPayrollSystemAdapter pubSub;

    public DualPayrollSystemAdapter(PayrollSystemAdapter jms, PubSubPayrollSystemAdapter pubSub) {
        this.jms = jms;
        this.pubSub = pubSub;
    }

    @Override
    public void sendEmployeeInfo(EmployeeDTO employeeDTO) {
        jms.sendEmployeeInfo(employeeDTO);
        try {
            pubSub.sendEmployeeInfo(employeeDTO);
        } catch (Throwable failure) {
            DualPublishOutcomes.record("payroll", "EmployeeId-" + employeeDTO.getId(), failure);
            return;
        }
        DualPublishOutcomes.confirmed("payroll", "EmployeeId-" + employeeDTO.getId());
    }
}
