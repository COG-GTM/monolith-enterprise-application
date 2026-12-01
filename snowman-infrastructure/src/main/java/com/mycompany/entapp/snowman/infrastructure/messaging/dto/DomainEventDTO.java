/*
 * |-------------------------------------------------
 * | Copyright © 2017 Colin But. All rights reserved.
 * |-------------------------------------------------
 */
package com.mycompany.entapp.snowman.infrastructure.messaging.dto;

import org.apache.commons.lang3.builder.ToStringBuilder;

import java.io.Serializable;
import java.util.Date;

public class DomainEventDTO implements Serializable {

    private static final long serialVersionUID = 1L;

    private String context;
    private String eventType;
    private int aggregateId;
    private Date occurredAt;

    public String getContext() {
        return context;
    }

    public void setContext(String context) {
        this.context = context;
    }

    public String getEventType() {
        return eventType;
    }

    public void setEventType(String eventType) {
        this.eventType = eventType;
    }

    public int getAggregateId() {
        return aggregateId;
    }

    public void setAggregateId(int aggregateId) {
        this.aggregateId = aggregateId;
    }

    public Date getOccurredAt() {
        return occurredAt;
    }

    public void setOccurredAt(Date occurredAt) {
        this.occurredAt = occurredAt;
    }

    @Override
    public String toString() {
        return new ToStringBuilder(this)
            .append("context", context)
            .append("eventType", eventType)
            .append("aggregateId", aggregateId)
            .append("occurredAt", occurredAt)
            .toString();
    }
}
