/*
 * |-------------------------------------------------
 * | Copyright © 2017 Colin But. All rights reserved.
 * |-------------------------------------------------
 */
package com.mycompany.entapp.snowman.domain.event;

import org.apache.commons.lang3.builder.ToStringBuilder;

import java.io.Serializable;
import java.util.Date;

/**
 * Something that happened inside a bounded context and that other contexts may react to asynchronously.
 */
public final class DomainEvent implements Serializable {

    private static final long serialVersionUID = 1L;

    public enum Type {
        CREATED, UPDATED, DELETED
    }

    private final String context;
    private final Type type;
    private final int aggregateId;
    private final Date occurredAt;

    public DomainEvent(String context, Type type, int aggregateId) {
        this(context, type, aggregateId, new Date());
    }

    public DomainEvent(String context, Type type, int aggregateId, Date occurredAt) {
        this.context = context;
        this.type = type;
        this.aggregateId = aggregateId;
        this.occurredAt = new Date(occurredAt.getTime());
    }

    public String getContext() {
        return context;
    }

    public Type getType() {
        return type;
    }

    public int getAggregateId() {
        return aggregateId;
    }

    public Date getOccurredAt() {
        return new Date(occurredAt.getTime());
    }

    @Override
    public String toString() {
        return new ToStringBuilder(this)
            .append("context", context)
            .append("type", type)
            .append("aggregateId", aggregateId)
            .append("occurredAt", occurredAt)
            .toString();
    }
}
