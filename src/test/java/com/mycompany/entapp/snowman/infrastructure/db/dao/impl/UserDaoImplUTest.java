package com.mycompany.entapp.snowman.infrastructure.db.dao.impl;

import com.mycompany.entapp.snowman.domain.model.User;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

import javax.sql.rowset.RowSetMetaDataImpl;
import javax.sql.rowset.RowSetProvider;
import java.sql.Types;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class UserDaoImplUTest {

    @Mock
    private JdbcTemplate jdbcTemplate;

    @InjectMocks
    private UserDaoImpl sut;

    @Test
    void findUserMapsOnlyTheProjectedIdAndUsername() throws Exception {
        var columns = new RowSetMetaDataImpl();
        columns.setColumnCount(2);
        columns.setColumnName(1, "id");
        columns.setColumnType(1, Types.INTEGER);
        columns.setColumnName(2, "username");
        columns.setColumnType(2, Types.VARCHAR);
        try (var row = RowSetProvider.newFactory().createCachedRowSet()) {
            row.setMetaData(columns);
            row.moveToInsertRow();
            row.updateInt("id", 7);
            row.updateString("username", "pilot-user");
            row.insertRow();
            row.moveToCurrentRow();
            row.beforeFirst();
            row.next();

            when(jdbcTemplate.queryForObject(eq("SELECT id, username FROM user where id = ?"),
                eq(new Object[]{7}), any(RowMapper.class)))
                .thenAnswer(invocation -> invocation.<RowMapper<?>>getArgument(2).mapRow(row, 0));

            User user = sut.findUser(7);

            assertEquals(7, user.getUserId());
            assertEquals("pilot-user", user.getUsername());
        }
    }
}
