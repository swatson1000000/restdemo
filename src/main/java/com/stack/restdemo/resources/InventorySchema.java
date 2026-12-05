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
public class InventorySchema {

    private static final String TABLE = "\"REST\".inventory";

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
                        + "item_id BIGINT, "
                        + "product TEXT, "
                        + "previous_value TEXT, "
                        + "op TEXT, "
                        + "changed_at TIMESTAMPTZ NOT NULL DEFAULT now())",
                "ALTER TABLE " + TABLE + " ALTER COLUMN product DROP NOT NULL",
                "ALTER TABLE " + TABLE + " ADD COLUMN IF NOT EXISTS item_id BIGINT",
                "ALTER TABLE " + TABLE + " ADD COLUMN IF NOT EXISTS op TEXT",
                "ALTER TABLE " + TABLE + " ADD COLUMN IF NOT EXISTS is_current BOOLEAN NOT NULL DEFAULT FALSE",
                "ALTER TABLE " + TABLE + " ADD COLUMN IF NOT EXISTS quantity INTEGER NOT NULL DEFAULT 0",
                "ALTER TABLE " + TABLE + " ADD COLUMN IF NOT EXISTS price NUMERIC(10,2) NOT NULL DEFAULT 0",
                "ALTER TABLE " + TABLE + " ADD COLUMN IF NOT EXISTS reorder_at INTEGER NOT NULL DEFAULT 0",
                "ALTER TABLE " + TABLE + " ADD COLUMN IF NOT EXISTS changed_by TEXT NOT NULL DEFAULT 'anonymous'",
                "UPDATE " + TABLE + " SET item_id = id WHERE item_id IS NULL",
                "UPDATE " + TABLE + " SET op = CASE"
                        + "  WHEN product IS NOT NULL AND previous_value IS NULL THEN 'add'"
                        + "  WHEN product IS NOT NULL AND previous_value IS NOT NULL THEN 'update'"
                        + "  WHEN product IS NULL THEN 'delete' END"
                        + " WHERE op IS NULL",
                "UPDATE " + TABLE + " SET is_current = TRUE WHERE id IN ("
                        + "  SELECT DISTINCT ON (item_id) id FROM " + TABLE
                        + "  ORDER BY item_id, id DESC)",
                "CREATE INDEX IF NOT EXISTS inventory_item_id_idx ON " + TABLE + " (item_id)",
                "INSERT INTO " + TABLE + " (item_id, product, previous_value, op, is_current)"
                        + " SELECT item_id, NULL, product, 'dedup', TRUE FROM ("
                        + "   SELECT id, item_id, product,"
                        + "          ROW_NUMBER() OVER (PARTITION BY product ORDER BY id DESC) AS rn"
                        + "   FROM " + TABLE + " WHERE is_current AND product IS NOT NULL"
                        + " ) t WHERE rn > 1",
                "UPDATE " + TABLE + " SET is_current = FALSE WHERE id IN ("
                        + "   SELECT id FROM ("
                        + "     SELECT id, product,"
                        + "            ROW_NUMBER() OVER (PARTITION BY product ORDER BY id DESC) AS rn"
                        + "     FROM " + TABLE + " WHERE is_current AND product IS NOT NULL"
                        + "   ) t WHERE rn > 1)",
                "CREATE UNIQUE INDEX IF NOT EXISTS inventory_product_unique_idx ON " + TABLE
                        + " (product) WHERE is_current AND product IS NOT NULL",
                "CREATE OR REPLACE FUNCTION \"REST\".inv_make_current()"
                        + " RETURNS TRIGGER AS $$"
                        + " BEGIN"
                        + "   IF NEW.item_id IS NULL THEN NEW.item_id := NEW.id; END IF;"
                        + "   UPDATE \"REST\".inventory SET is_current = FALSE"
                        + "     WHERE item_id = NEW.item_id AND is_current;"
                        + "   NEW.is_current := TRUE;"
                        + "   RETURN NEW;"
                        + " END; $$ LANGUAGE plpgsql",
                "DROP TRIGGER IF EXISTS inv_set_item_id ON " + TABLE,
                "CREATE OR REPLACE TRIGGER inv_make_current BEFORE INSERT ON " + TABLE
                        + " FOR EACH ROW EXECUTE FUNCTION \"REST\".inv_make_current()",
                "DO $$ BEGIN"
                        + "   IF NOT EXISTS ("
                        + "     SELECT 1 FROM pg_constraint"
                        + "      WHERE conname = 'inventory_quantity_nonneg'"
                        + "        AND conrelid = '\"REST\".inventory'::regclass"
                        + "   ) THEN"
                        + "     ALTER TABLE \"REST\".inventory"
                        + "       ADD CONSTRAINT inventory_quantity_nonneg CHECK (quantity >= 0);"
                        + "   END IF;"
                        + " END $$"
        };
        try (Connection c = ds.getConnection();
             Statement st = c.createStatement()) {
            for (String sql : ddl) {
                st.executeUpdate(sql);
            }
        } catch (SQLException e) {
            throw new IllegalStateException("inventory schema init failed", e);
        }
    }
}
