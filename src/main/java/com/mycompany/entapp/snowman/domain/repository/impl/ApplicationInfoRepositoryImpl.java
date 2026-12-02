/*
 * |-------------------------------------------------
 * | Copyright © 2018 Colin But. All rights reserved.
 * |-------------------------------------------------
 */
package com.mycompany.entapp.snowman.domain.repository.impl;

import com.mycompany.entapp.snowman.domain.model.AppInfo;
import com.mycompany.entapp.snowman.domain.repository.ApplicationInfoRepository;
import com.mycompany.entapp.snowman.infrastructure.db.dao.ApplicationInfoDao;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import jakarta.annotation.PostConstruct;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.LongSupplier;

@Component
public class ApplicationInfoRepositoryImpl implements ApplicationInfoRepository {

    private static final Logger LOGGER = LoggerFactory.getLogger(ApplicationInfoRepositoryImpl.class);
    private static final long EMPTY_CACHE_NANOS = TimeUnit.SECONDS.toNanos(1);

    private final ApplicationInfoDao applicationInfoDao;
    private final LongSupplier nanoTime;

    private final ReentrantLock refreshLock = new ReentrantLock();
    private volatile Map<Integer, AppInfo> appInfoMap = Map.of();
    private Long emptyLoadedAt;

    @Autowired
    public ApplicationInfoRepositoryImpl(ApplicationInfoDao applicationInfoDao) {
        this(applicationInfoDao, System::nanoTime);
    }

    ApplicationInfoRepositoryImpl(ApplicationInfoDao applicationInfoDao, LongSupplier nanoTime) {
        this.applicationInfoDao = applicationInfoDao;
        this.nanoTime = nanoTime;
    }

    @PostConstruct
    public void initialize() {
        getAppInfoMap();
    }

    private Map<Integer, AppInfo> loadAppInfo() {
        LOGGER.info("Loading AppInfo from Database");

        Map<Integer, AppInfo> loaded = new HashMap<>();
        List<AppInfo> appInfos = applicationInfoDao.loadApplicationInfos();
        for (AppInfo appInfo : appInfos) {
            loaded.put(appInfo.getId(), appInfo);
        }
        return Map.copyOf(loaded);
    }

    @Override
    public Map<Integer, AppInfo> getAppInfoMap() {
        if (!appInfoMap.isEmpty() || !refreshLock.tryLock()) {
            return appInfoMap;
        }
        try {
            if (appInfoMap.isEmpty() &&
                    (emptyLoadedAt == null || nanoTime.getAsLong() - emptyLoadedAt >= EMPTY_CACHE_NANOS)) {
                appInfoMap = loadAppInfo();
                if (appInfoMap.isEmpty()) {
                    emptyLoadedAt = nanoTime.getAsLong();
                }
            }
            return appInfoMap;
        } finally {
            refreshLock.unlock();
        }
    }
}
