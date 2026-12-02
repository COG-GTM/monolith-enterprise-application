/*
 * |-------------------------------------------------
 * | Copyright © 2018 Colin But. All rights reserved.
 * |-------------------------------------------------
 */
package com.mycompany.entapp.snowman.infrastructure.cache.impl;

import com.mycompany.entapp.snowman.infrastructure.cache.ClientCachePort;
import org.springframework.stereotype.Component;

@Component
public class ClientCacheAdapter implements ClientCachePort {

    @Override
    public boolean refreshCache() {
        return false;
    }
}
