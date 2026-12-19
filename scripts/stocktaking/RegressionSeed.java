import java.sql.DriverManager;
import org.flywaydb.core.Flyway;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

/** Disposable schemas on the regression server only. Never use the development MySQL service. */
class RegressionSeed {
    public static void main(String[] args) throws Exception {
        String password = System.getenv("SPD_DB_PASSWORD");
        String hash = new BCryptPasswordEncoder().encode(System.getenv("SPD_E2E_PASSWORD"));
        for (String schema : new String[]{"ispd", "ispd_commitcheck", "ispd_rollbackcheck"}) {
            String url = "jdbc:mysql://127.0.0.1:34317/" + schema
                    + "?allowPublicKeyRetrieval=true&useSSL=false&serverTimezone=Asia/Shanghai";
            String target = switch (schema) {
                case "ispd" -> "70"; // Pending legacy documents must predate V71 route snapshots.
                case "ispd_commitcheck" -> "133";
                default -> "latest";
            };
            Flyway.configure().dataSource(url, "root", password).target(target).load().migrate();
            try (var c = DriverManager.getConnection(url, "root", password);
                 var st = c.createStatement()) {
                if (schema.equals("ispd")) {
                    st.executeUpdate("""
                            INSERT INTO approval_flow_step(flow_id,step_order,step_name,approver_type,user_id)
                            SELECT flow_id,n,concat('Review ',n),'user',1 FROM approval_flow
                            CROSS JOIN (SELECT 2 n UNION ALL SELECT 3 UNION ALL SELECT 4) steps
                            WHERE feature_code='pending-product-catalog' AND node_code='initial-review'
                            AND scope_type='global' AND scope_id='default'
                            """);
                    try (var ps = c.prepareStatement("""
                            INSERT INTO pending_product_application(application_no,application_type,product_snapshot,approval_status)
                            VALUES (?, '新品准入','{}',?)
                            """)) {
                        for (int i = 0; i < 147; i++) {
                            ps.setString(1, "REG-" + i);
                            ps.setString(2, "pending_step_" + (1 + i % 4));
                            ps.addBatch();
                        }
                        ps.executeBatch();
                    }
                    Flyway.configure().dataSource(url, "root", password).target("85").load().migrate();
                    try (var rows = st.executeQuery("SELECT COUNT(*) FROM pending_product_application WHERE approval_status LIKE 'pending_step_%'")) {
                        if (!rows.next() || rows.getInt(1) != 147) throw new IllegalStateException("Missing legacy routes");
                    }
                } else {
                    if (schema.equals("ispd_commitcheck")) {
                        // Exercise the upgrade path before running the current application.
                        Flyway.configure().dataSource(url, "root", password).target("latest").load().migrate();
                    }
                    st.executeUpdate("""
                            UPDATE approval_flow f JOIN approval_flow_step s ON s.flow_id=f.flow_id
                            JOIN sys_role r ON r.role_code='admin'
                            SET f.data_scope=1,s.data_scope=1,s.role_id=r.role_id,s.approver_type='role',s.allow_self_approve=1
                            WHERE f.node_code IN ('order-approval','receiving-approval')
                            """);
                    try (var ps = c.prepareStatement("UPDATE sys_user SET password=? WHERE username='admin'")) {
                        ps.setString(1, hash);
                        if (ps.executeUpdate() != 1) throw new IllegalStateException("Missing fixture account");
                    }
                    st.executeUpdate("UPDATE warehouse SET warehouse_type='一级库' WHERE warehouse_code='WH-CENTER'");
                    if (schema.equals("ispd_commitcheck"))
                        st.executeUpdate("UPDATE warehouse SET receiving_enabled=1 WHERE warehouse_code='WH-ORTH'");
                }
            }
        }
    }
}
