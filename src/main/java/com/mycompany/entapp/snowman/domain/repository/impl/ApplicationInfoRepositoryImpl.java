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

@Component
public class ApplicationInfoRepositoryImpl implements ApplicationInfoRepository {

    private static final Logger LOGGER = LoggerFactory.getLogger(ApplicationInfoRepositoryImpl.class);

    @Autowired
    private ApplicationInfoDao applicationInfoDao;

    private Map<Integer, AppInfo> appInfoMap = Map.of();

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
    public synchronized Map<Integer, AppInfo> getAppInfoMap() {
        if (appInfoMap.isEmpty()) {
            appInfoMap = loadAppInfo();
        }
        return appInfoMap;
    }
}
