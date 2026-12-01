/*
 * |-------------------------------------------------
 * | Copyright © 2017 Colin But. All rights reserved.
 * |-------------------------------------------------
 */
package com.mycompany.entapp.snowman.domain.project.event;

import com.mycompany.entapp.snowman.domain.event.DomainEvent;

public final class ProjectEvents {

    public static final String CONTEXT = "project";

    private ProjectEvents() {
    }

    public static DomainEvent created(int id) {
        return new DomainEvent(CONTEXT, DomainEvent.Type.CREATED, id);
    }

    public static DomainEvent updated(int id) {
        return new DomainEvent(CONTEXT, DomainEvent.Type.UPDATED, id);
    }

    public static DomainEvent deleted(int id) {
        return new DomainEvent(CONTEXT, DomainEvent.Type.DELETED, id);
    }
}
