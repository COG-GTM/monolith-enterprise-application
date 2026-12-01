/*
 * |-------------------------------------------------
 * | Copyright © 2017 Colin But. All rights reserved.
 * |-------------------------------------------------
 */
package com.mycompany.entapp.snowman.domain.user.repository;

import com.mycompany.entapp.snowman.domain.user.model.User;

public interface UserRepository {

    User findUser(int userId);

    void saveUser(User user);

    boolean removeUser(int userId);
}
