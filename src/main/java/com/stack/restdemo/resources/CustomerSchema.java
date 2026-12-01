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
public class CustomerSchema {

    private static final String TABLE = "\"STEVE\".customer";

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
                        + "customer_id BIGINT, "
                        + "first_name TEXT, "
                        + "last_name TEXT, "
                        + "address TEXT, "
                        + "age INTEGER, "
                        + "previous_value TEXT, "
                        + "op TEXT, "
                        + "changed_at TIMESTAMPTZ NOT NULL DEFAULT now(), "
                        + "is_current BOOLEAN NOT NULL DEFAULT FALSE, "
                        + "changed_by TEXT NOT NULL DEFAULT 'anonymous')",
                "CREATE INDEX IF NOT EXISTS customer_customer_id_idx ON " + TABLE + " (customer_id)",
                "CREATE OR REPLACE FUNCTION \"STEVE\".cust_make_current()"
                        + " RETURNS TRIGGER AS $$"
                        + " BEGIN"
                        + "   IF NEW.customer_id IS NULL THEN NEW.customer_id := NEW.id; END IF;"
                        + "   UPDATE \"STEVE\".customer SET is_current = FALSE"
                        + "     WHERE customer_id = NEW.customer_id AND is_current;"
                        + "   NEW.is_current := TRUE;"
                        + "   RETURN NEW;"
                        + " END; $$ LANGUAGE plpgsql",
                "CREATE OR REPLACE TRIGGER cust_make_current BEFORE INSERT ON " + TABLE
                        + " FOR EACH ROW EXECUTE FUNCTION \"STEVE\".cust_make_current()"
        };
        try (Connection c = ds.getConnection();
             Statement st = c.createStatement()) {
            for (String sql : ddl) {
                st.executeUpdate(sql);
            }
        } catch (SQLException e) {
            throw new IllegalStateException("customer schema init failed", e);
        }
    }
}
