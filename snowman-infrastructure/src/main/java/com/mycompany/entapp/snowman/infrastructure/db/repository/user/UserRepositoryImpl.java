/*
 * |-------------------------------------------------
 * | Copyright © 2017 Colin But. All rights reserved.
 * |-------------------------------------------------
 */
package com.mycompany.entapp.snowman.infrastructure.db.repository.user;

import com.mycompany.entapp.snowman.domain.user.model.User;
import com.mycompany.entapp.snowman.domain.user.repository.UserRepository;
import com.mycompany.entapp.snowman.infrastructure.db.dao.user.UserDao;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

@Component
public class UserRepositoryImpl implements UserRepository {

    @Autowired
    private UserDao userDao;

    @Override
    public User findUser(int userId) {
        return userDao.findUser(userId);
    }

    @Override
    public void saveUser(User user) {
        userDao.saveUser(user);
    }

    @Override
    public boolean removeUser(int userId) {
        return userDao.removeUser(userId) > 0;
    }
}
