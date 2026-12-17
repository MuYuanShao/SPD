import java.sql.DriverManager;
import org.flywaydb.core.Flyway;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

/** Only run against the empty, randomly credentialed instance owned by test-stocktaking-isolated.ps1. */
class Seed {
    public static void main(String[] args) throws Exception {
        String url = System.getenv("SPD_DB_URL");
        String password = System.getenv("SPD_DB_PASSWORD");
        if (args.length != 1 || !url.startsWith("jdbc:mysql://127.0.0.1:" + args[0] + "/pdverify?")) {
            throw new IllegalArgumentException("Expected the isolated fixture database");
        }
        Flyway.configure().dataSource(url, "root", password).target("134").load().migrate();
        try (var connection = DriverManager.getConnection(url, "root", password);
             var statement = connection.createStatement();
             var admin = connection.prepareStatement("UPDATE sys_user SET password=?, status=1, deleted=0 WHERE username='admin'")) {
            statement.executeUpdate("UPDATE product SET is_high_value=1 WHERE product_id=1");
            statement.executeUpdate("""
                    INSERT INTO inventory_stocktaking(stocktaking_no,warehouse_id,stocktaking_type,status)
                    VALUES ('OLD-DRAFT',1,'legacy','draft'),('OLD-DONE',1,'legacy','approved')
                    """);
            statement.executeUpdate("""
                    INSERT INTO inventory_stocktaking_item(stocktaking_id,product_id,system_qty,actual_qty,diff_qty)
                    SELECT stocktaking_id,1,10,9,-1 FROM inventory_stocktaking
                    """);
            admin.setString(1, new BCryptPasswordEncoder().encode(System.getenv("SPD_E2E_PASSWORD")));
            if (admin.executeUpdate() != 1) throw new IllegalStateException("Missing fixture admin");
        }
    }
}
