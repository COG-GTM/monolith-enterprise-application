/*
 * |-------------------------------------------------
 * | Copyright © 2017 Colin But. All rights reserved.
 * |-------------------------------------------------
 */
package com.mycompany.entapp.snowman.infrastructure.db.dao.impl;

import com.mycompany.entapp.snowman.infrastructure.db.dao.UserDao;
import com.mycompany.entapp.snowman.domain.model.User;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.sql.ResultSet;
import java.sql.SQLException;

@Repository
public class UserDaoImpl implements UserDao {

    private static final String GET_USER_WITH_USERID_QUERY = "SELECT * FROM user where id = ?";

    private static final String DELETE_USER_WITH_USERID = "DELETE FROM user where id = ?";
    private static final String DELETE_USER_WITH_USERID_AND_SUBJECT = "DELETE FROM user where id = ? and iap_subject = ?";
    private static final String DELETE_UNBOUND_USER = "DELETE FROM user where id = ? and iap_subject IS NULL";
    private static final String BOUND_USER_EXISTS = "SELECT EXISTS(SELECT 1 FROM user where id = ? and iap_subject IS NOT NULL)";

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Override
    public User findUser(int userId) {

        return (User) jdbcTemplate.queryForObject(GET_USER_WITH_USERID_QUERY, new Object[]{userId}, new RowMapper<Object>() {
            @Override
            public Object mapRow(ResultSet rs, int i) throws SQLException {
                User user = new User();
                user.setUserId(rs.getInt("id"));
                user.setFirstname(rs.getString("firstname"));
                user.setLastname(rs.getString("secondname"));
                user.setUsername(rs.getString("username"));
                user.setPassword(rs.getString("password"));
                user.setEmail(rs.getString("email"));
                user.setIapSubject(rs.getString("iap_subject"));
                return user;
            }
        });
    }

    @Override
    public void saveUser(User user) {
        // TODO implement
        throw new RuntimeException("Not Yet Implemented");
    }

    @Override
    public boolean removeUser(int userId) {
        return jdbcTemplate.update(DELETE_USER_WITH_USERID, userId) > 0;
    }

    @Override
    public boolean removeUser(int userId, String subject) {
        return jdbcTemplate.update(DELETE_USER_WITH_USERID_AND_SUBJECT, userId, subject) > 0;
    }

    @Override
    public boolean removeUnboundUser(int userId) {
        return jdbcTemplate.update(DELETE_UNBOUND_USER, userId) > 0
            || Boolean.FALSE.equals(jdbcTemplate.queryForObject(BOUND_USER_EXISTS, Boolean.class, userId));
    }
}
