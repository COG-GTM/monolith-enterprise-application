/*
 * |-------------------------------------------------
 * | Copyright © 2018 Colin But. All rights reserved.
 * |-------------------------------------------------
 */
package com.mycompany.entapp.snowman.domain;

import com.mycompany.entapp.snowman.domain.model.Project;

import java.time.Instant;
import java.util.Date;

public final class ProjectTestHelper {

    private ProjectTestHelper(){
    }

    public static Project getProject() {
        Project project = new Project();
        project.setId(1);
        project.setProjectTitle("Project");
        project.setDateStarted(Date.from(Instant.parse("2018-01-01T12:00:00Z")));
        project.setDateEnded(Date.from(Instant.parse("2020-01-01T12:00:00Z")));
        return project;
    }
}
