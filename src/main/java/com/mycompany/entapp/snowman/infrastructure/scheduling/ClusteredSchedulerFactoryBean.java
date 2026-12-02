package com.mycompany.entapp.snowman.infrastructure.scheduling;

import org.quartz.SchedulerException;
import org.springframework.scheduling.quartz.SchedulerFactoryBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

public class ClusteredSchedulerFactoryBean extends SchedulerFactoryBean {

    private final TransactionTemplate registrationTransaction;

    public ClusteredSchedulerFactoryBean(PlatformTransactionManager transactionManager) {
        registrationTransaction = new TransactionTemplate(transactionManager);
        registrationTransaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    @Override
    protected void registerJobsAndTriggers() throws SchedulerException {
        // Quartz rechecks existence under its insert lock; it must see the winner's commit.
        SchedulerException failure = registrationTransaction.execute(status -> {
            try {
                super.registerJobsAndTriggers();
                return null;
            } catch (SchedulerException e) {
                status.setRollbackOnly();
                return e;
            }
        });
        if (failure != null) {
            throw failure;
        }
    }
}
