/*
 * |-------------------------------------------------
 * | Copyright © 2017 Colin But. All rights reserved.
 * |-------------------------------------------------
 */
package com.mycompany.entapp.snowman.domain.service.impl;

import com.mycompany.entapp.snowman.infrastructure.db.dao.UserDao;
import com.mycompany.entapp.snowman.domain.model.User;
import com.mycompany.entapp.snowman.domain.service.UserService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

@Service
public class UserServiceImpl implements UserService {

    @Autowired
    private UserDao userDao;

    @Override
    public User findUser(String userId) {
        return userDao.findUser(Integer.parseInt(userId));
    }

    @Override
    public void createUser(User user){
        userDao.saveUser(user);
    }

    @Override
    public void updateUser(User user){
        userDao.saveUser(user);
    }

    @Override
    public boolean deleteUser(int userId) {
        return userDao.removeUser(userId);
    }

    @Override
    public boolean deleteUser(int userId, String subject) {
        return userDao.removeUser(userId, subject);
    }

    @Override
    public boolean deleteUnboundUser(int userId) {
        return userDao.removeUnboundUser(userId);
    }

}
