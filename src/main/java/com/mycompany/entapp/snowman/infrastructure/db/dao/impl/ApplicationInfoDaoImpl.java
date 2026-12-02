/*
 * |-------------------------------------------------
 * | Copyright © 2017 Colin But. All rights reserved.
 * |-------------------------------------------------
 */
package com.mycompany.entapp.snowman.infrastructure.db.dao.impl;

import com.mycompany.entapp.snowman.infrastructure.db.dao.AbstractJDBCDao;
import com.mycompany.entapp.snowman.infrastructure.db.dao.ApplicationInfoDao;
import com.mycompany.entapp.snowman.domain.model.AppInfo;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Repository;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;

@Repository
public class ApplicationInfoDaoImpl extends AbstractJDBCDao implements ApplicationInfoDao {

    private static final Logger LOG = LoggerFactory.getLogger(ApplicationInfoDaoImpl.class);

    private static final String SELECT_FROM_APP_INFO_QUERY = "SELECT /*+ MAX_EXECUTION_TIME(3000) */ * FROM app_info";
    private static final int NETWORK_TIMEOUT_MS = 2000;

    public ApplicationInfoDaoImpl(DataSource dataSource) {
        super(dataSource);
    }

    @Override
    public List<AppInfo> loadApplicationInfos() {

        LOG.info("Loading Application Infos from the database...");

        List<AppInfo> appInfos = new ArrayList<>();

        try (Connection connection = getConnection()) {
            int currentTimeout = connection.getNetworkTimeout();
            if (currentTimeout == 0 || currentTimeout > NETWORK_TIMEOUT_MS) {
                connection.setNetworkTimeout(Runnable::run, NETWORK_TIMEOUT_MS);
            }
            try (Statement stmt = connection.createStatement();
                 ResultSet rs = stmt.executeQuery(SELECT_FROM_APP_INFO_QUERY)) {
                while(rs.next()) {
                    AppInfo appInfo = new AppInfo();
                    appInfo.setId(rs.getInt("id"));
                    appInfo.setVersion(rs.getString("version"));
                    appInfos.add(appInfo);
                }
            }

        } catch (SQLException e) {
            LOG.error("Application info query failed (SQL state {})", e.getSQLState());
        }

        return appInfos;
    }
}
