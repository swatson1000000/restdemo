package com.stack.restdemo.resources;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;

import javax.sql.DataSource;

import jakarta.annotation.PostConstruct;
import jakarta.annotation.Resource;
import jakarta.ejb.Singleton;
import jakarta.ejb.Startup;

@Singleton
@Startup
public class UserSchema {

    private static final String TABLE = "\"REST\".users";

    @Resource(lookup = "jdbc/steve")
    private DataSource ds;

    void setDataSource(DataSource ds) {
        this.ds = ds;
    }

    @PostConstruct
    public void init() {
        String[] ddl = {
                "CREATE TABLE IF NOT EXISTS " + TABLE + " ("
                        + "id BIGSERIAL PRIMARY KEY, "
                        + "user_id BIGINT, "
                        + "username TEXT NOT NULL, "
                        + "password TEXT NOT NULL, "
                        + "previous_value TEXT, "
                        + "op TEXT, "
                        + "changed_at TIMESTAMPTZ NOT NULL DEFAULT now(), "
                        + "is_current BOOLEAN NOT NULL DEFAULT FALSE, "
                        + "changed_by TEXT NOT NULL DEFAULT 'anonymous')",
                "ALTER TABLE " + TABLE
                        + " ADD COLUMN IF NOT EXISTS superuser BOOLEAN NOT NULL DEFAULT FALSE",
                "CREATE INDEX IF NOT EXISTS users_user_id_idx ON " + TABLE + " (user_id)",
                "CREATE UNIQUE INDEX IF NOT EXISTS users_username_unique_idx ON " + TABLE
                        + " (username) WHERE is_current",
                "CREATE OR REPLACE FUNCTION \"REST\".users_make_current()"
                        + " RETURNS TRIGGER AS $$"
                        + " BEGIN"
                        + "   IF NEW.user_id IS NULL THEN NEW.user_id := NEW.id; END IF;"
                        + "   UPDATE \"REST\".users SET is_current = FALSE"
                        + "     WHERE user_id = NEW.user_id AND is_current;"
                        + "   NEW.is_current := TRUE;"
                        + "   RETURN NEW;"
                        + " END; $$ LANGUAGE plpgsql",
                "CREATE OR REPLACE TRIGGER users_make_current BEFORE INSERT ON " + TABLE
                        + " FOR EACH ROW EXECUTE FUNCTION \"REST\".users_make_current()",
                "INSERT INTO " + TABLE + " (username, password, op, superuser)"
                        + " SELECT 'Steve', md5('chicag0'), 'add', TRUE"
                        + " WHERE NOT EXISTS (SELECT 1 FROM " + TABLE
                        + " WHERE username = 'Steve' AND is_current)",
                // Idempotently elevate Steve if he's already present but not a superuser
                // (append-only: insert a new row carrying the current password forward).
                "INSERT INTO " + TABLE
                        + " (user_id, username, password, previous_value, op, changed_by, superuser)"
                        + " SELECT user_id, username, password,"
                        + "        json_build_object('superuser', superuser)::text,"
                        + "        'update', 'schema-init', TRUE"
                        + " FROM " + TABLE
                        + " WHERE username = 'Steve' AND is_current AND NOT superuser",
                "INSERT INTO " + TABLE + " (username, password, op, superuser)"
                        + " SELECT 'Molly', md5('chicag0'), 'add', FALSE"
                        + " WHERE NOT EXISTS (SELECT 1 FROM " + TABLE
                        + " WHERE username = 'Molly' AND is_current)"
        };
        try (Connection c = ds.getConnection();
             Statement st = c.createStatement()) {
            for (String sql : ddl) {
                st.executeUpdate(sql);
            }
        } catch (SQLException e) {
            throw new IllegalStateException("users schema init failed", e);
        }
    }
}
