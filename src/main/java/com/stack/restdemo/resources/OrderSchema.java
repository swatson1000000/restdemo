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
public class OrderSchema {

    private static final String TABLE = "\"STEVE\".orders";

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
                        + "customer_id BIGINT NOT NULL, "
                        + "item_id BIGINT NOT NULL, "
                        + "quantity INTEGER NOT NULL, "
                        + "date_ordered TIMESTAMPTZ NOT NULL DEFAULT now(), "
                        + "date_shipped TIMESTAMPTZ, "
                        + "cancelled BOOLEAN NOT NULL DEFAULT FALSE, "
                        + "changed_at TIMESTAMPTZ NOT NULL DEFAULT now(), "
                        + "changed_by TEXT NOT NULL DEFAULT 'anonymous')",
                "CREATE INDEX IF NOT EXISTS orders_customer_id_idx ON " + TABLE + " (customer_id)",
                "CREATE INDEX IF NOT EXISTS orders_item_id_idx ON " + TABLE + " (item_id)",
                "CREATE OR REPLACE FUNCTION \"STEVE\".orders_touch_changed_at()"
                        + " RETURNS TRIGGER AS $$"
                        + " BEGIN"
                        + "   NEW.changed_at := now();"
                        + "   RETURN NEW;"
                        + " END; $$ LANGUAGE plpgsql",
                "CREATE OR REPLACE TRIGGER orders_touch_changed_at BEFORE UPDATE ON " + TABLE
                        + " FOR EACH ROW EXECUTE FUNCTION \"STEVE\".orders_touch_changed_at()"
        };
        try (Connection c = ds.getConnection();
             Statement st = c.createStatement()) {
            for (String sql : ddl) {
                st.executeUpdate(sql);
            }
        } catch (SQLException e) {
            throw new IllegalStateException("orders schema init failed", e);
        }
    }
}
