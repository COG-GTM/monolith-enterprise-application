/*
 * |-------------------------------------------------
 * | Copyright © 2018 Colin But. All rights reserved.
 * |-------------------------------------------------
 */
package com.mycompany.entapp.snowman.infrastructure.cache;

public interface ClientCachePort {
    String CLIENT_FIND_CACHE = "clientFindCache";

    void refreshCache();
}
