/*
 * |-------------------------------------------------
 * | Copyright © 2017 Colin But. All rights reserved.
 * |-------------------------------------------------
 */
package com.mycompany.entapp.snowman.infrastructure.messaging.converter;

import com.mycompany.entapp.snowman.domain.event.DomainEvent;
import com.mycompany.entapp.snowman.infrastructure.messaging.dto.DomainEventDTO;

public final class DomainEventDTOConverter {

    private DomainEventDTOConverter() {
    }

    public static DomainEventDTO convertToDomainEventDTO(DomainEvent event) {
        DomainEventDTO dto = new DomainEventDTO();
        dto.setContext(event.getContext());
        dto.setEventType(event.getType().name());
        dto.setAggregateId(event.getAggregateId());
        dto.setOccurredAt(event.getOccurredAt());
        return dto;
    }
}
