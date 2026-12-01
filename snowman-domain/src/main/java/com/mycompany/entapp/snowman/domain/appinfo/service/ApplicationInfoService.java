/*
 * |-------------------------------------------------
 * | Copyright © 2017 Colin But. All rights reserved.
 * |-------------------------------------------------
 */
package com.mycompany.entapp.snowman.domain.appinfo.service;

import com.mycompany.entapp.snowman.domain.exception.BusinessException;
import com.mycompany.entapp.snowman.domain.appinfo.model.AppInfo;

public interface ApplicationInfoService {
    AppInfo getAppInfo() throws BusinessException;
}
