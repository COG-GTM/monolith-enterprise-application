/*
 * |-------------------------------------------------
 * | Copyright © 2018 Colin But. All rights reserved.
 * |-------------------------------------------------
 */
package com.mycompany.entapp.snowman.domain.repository.impl;

import com.mycompany.entapp.snowman.domain.model.AppInfo;
import com.mycompany.entapp.snowman.infrastructure.db.dao.ApplicationInfoDao;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.Mock;
import org.mockito.Mockito;
import org.mockito.junit.MockitoJUnitRunner;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.Assert.*;

@RunWith(MockitoJUnitRunner.class)
public class ApplicationInfoRepositoryImplUTest {

    @Mock
    private ApplicationInfoDao applicationInfoDao;

    private final AtomicLong nanoTime = new AtomicLong();
    private ApplicationInfoRepositoryImpl classUnderTest;

    @Before
    public void setUp() {
        classUnderTest = new ApplicationInfoRepositoryImpl(applicationInfoDao, nanoTime::get);
    }

    @Test
    public void testInitialize_shouldInitializeDataFromDatabase() {

        AppInfo appInfo = new AppInfo();
        appInfo.setId(1);
        appInfo.setVersion("1.0.0");

        List<AppInfo> appInfos = new ArrayList<>();
        appInfos.add(appInfo);

        Mockito.when(applicationInfoDao.loadApplicationInfos()).thenReturn(appInfos);

        classUnderTest.initialize();

        Map<Integer, AppInfo> appInfoMap = classUnderTest.getAppInfoMap();

        assertFalse(appInfoMap.isEmpty());
        assertEquals(appInfoMap.entrySet().iterator().next().getValue(), appInfo);
    }

    @Test
    public void retriesAnEmptyStartupLoadAndCachesTheRecoveredData() {
        AppInfo appInfo = new AppInfo();
        appInfo.setId(1);
        Mockito.when(applicationInfoDao.loadApplicationInfos()).thenReturn(List.of(), List.of(appInfo));

        classUnderTest.initialize();

        assertTrue(classUnderTest.getAppInfoMap().isEmpty());
        nanoTime.addAndGet(TimeUnit.SECONDS.toNanos(1));
        assertEquals(Map.of(1, appInfo), classUnderTest.getAppInfoMap());
        assertEquals(Map.of(1, appInfo), classUnderTest.getAppInfoMap());
        Mockito.verify(applicationInfoDao, Mockito.times(2)).loadApplicationInfos();
    }

    @Test
    public void concurrentReadersShareOneEmptyLoad() throws Exception {
        var loadStarted = new CountDownLatch(1);
        var releaseLoad = new CountDownLatch(1);
        var waiterStarted = new CountDownLatch(1);
        Mockito.when(applicationInfoDao.loadApplicationInfos()).thenAnswer(invocation -> {
            loadStarted.countDown();
            assertTrue(releaseLoad.await(5, TimeUnit.SECONDS));
            return List.of();
        });
        var threads = Executors.newFixedThreadPool(2);
        try {
            var first = threads.submit(classUnderTest::getAppInfoMap);
            assertTrue(loadStarted.await(5, TimeUnit.SECONDS));
            var second = threads.submit(() -> {
                waiterStarted.countDown();
                return classUnderTest.getAppInfoMap();
            });
            assertTrue(waiterStarted.await(5, TimeUnit.SECONDS));
            nanoTime.addAndGet(TimeUnit.SECONDS.toNanos(2));
            releaseLoad.countDown();
            assertTrue(first.get(5, TimeUnit.SECONDS).isEmpty());
            assertTrue(second.get(5, TimeUnit.SECONDS).isEmpty());
            Mockito.verify(applicationInfoDao).loadApplicationInfos();
        } finally {
            releaseLoad.countDown();
            threads.shutdownNow();
        }
    }

    @Test
    public void returnsEmptyWithoutWaitingForAnExpiredCacheRefresh() throws Exception {
        var refreshStarted = new CountDownLatch(1);
        var releaseRefresh = new CountDownLatch(1);
        AppInfo appInfo = new AppInfo();
        appInfo.setId(1);
        Mockito.when(applicationInfoDao.loadApplicationInfos()).thenReturn(List.of()).thenAnswer(invocation -> {
            refreshStarted.countDown();
            assertTrue(releaseRefresh.await(5, TimeUnit.SECONDS));
            return List.of(appInfo);
        });
        classUnderTest.initialize();
        nanoTime.addAndGet(TimeUnit.SECONDS.toNanos(1));

        var threads = Executors.newFixedThreadPool(2);
        try {
            var refresh = threads.submit(classUnderTest::getAppInfoMap);
            assertTrue(refreshStarted.await(5, TimeUnit.SECONDS));
            assertTrue(threads.submit(classUnderTest::getAppInfoMap).get(1, TimeUnit.SECONDS).isEmpty());
            releaseRefresh.countDown();
            assertEquals(Map.of(1, appInfo), refresh.get(5, TimeUnit.SECONDS));
            assertEquals(Map.of(1, appInfo), classUnderTest.getAppInfoMap());
            Mockito.verify(applicationInfoDao, Mockito.times(2)).loadApplicationInfos();
        } finally {
            releaseRefresh.countDown();
            threads.shutdownNow();
        }
    }

}
