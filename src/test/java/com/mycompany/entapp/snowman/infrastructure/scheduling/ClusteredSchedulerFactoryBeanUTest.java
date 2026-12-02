package com.mycompany.entapp.snowman.infrastructure.scheduling;

import org.junit.Test;
import org.quartz.ObjectAlreadyExistsException;
import org.quartz.Scheduler;
import org.quartz.Trigger;
import org.quartz.TriggerBuilder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.SimpleTransactionStatus;

import static org.junit.Assert.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

public class ClusteredSchedulerFactoryBeanUTest {

    @Test
    public void registrationUsesReadCommittedAndToleratesConcurrentRegistration() throws Exception {
        PlatformTransactionManager transactionManager = mock(PlatformTransactionManager.class);
        SimpleTransactionStatus status = new SimpleTransactionStatus();
        when(transactionManager.getTransaction(any())).thenAnswer(invocation -> {
            TransactionDefinition definition = invocation.getArgument(0);
            assertEquals(TransactionDefinition.ISOLATION_READ_COMMITTED, definition.getIsolationLevel());
            return status;
        });

        Scheduler scheduler = mock(Scheduler.class);
        Trigger trigger = TriggerBuilder.newTrigger().withIdentity("reporting")
            .forJob("reportJob").build();
        when(scheduler.scheduleJob(trigger)).thenThrow(new ObjectAlreadyExistsException(trigger));
        ClusteredSchedulerFactoryBean factory = new ClusteredSchedulerFactoryBean(transactionManager) {
            @Override
            public Scheduler getScheduler() {
                return scheduler;
            }
        };
        factory.setTriggers(trigger);

        factory.registerJobsAndTriggers();

        verify(scheduler).scheduleJob(trigger);
        verify(transactionManager).commit(status);
    }
}
