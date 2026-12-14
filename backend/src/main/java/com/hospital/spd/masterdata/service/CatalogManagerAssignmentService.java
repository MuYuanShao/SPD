package com.hospital.spd.masterdata.service;

import com.hospital.spd.common.OperatorContextProvider;
import com.hospital.spd.common.service.AuditLogService;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;

@Service
public class CatalogManagerAssignmentService {
    private final JdbcTemplate jdbc;
    private final CatalogApprovalRouteService routes;
    private final OperatorContextProvider operators;
    private final AuditLogService audit;

    public CatalogManagerAssignmentService(JdbcTemplate jdbc, CatalogApprovalRouteService routes,
            OperatorContextProvider operators, AuditLogService audit) {
        this.jdbc = jdbc;
        this.routes = routes;
        this.operators = operators;
        this.audit = audit;
    }

    public record Preview(int pending, int waiting, int skipped, List<String> assignments, String version) {}
    private record Target(long id, String no, int round, int order, long dept, long user, long step,
                          String status, String label) {}

    @Transactional(readOnly = true)
    public Preview preview(long flowId) {
        return process(flowId, null);
    }

    @Transactional
    public Preview apply(long flowId, String version) {
        if (version == null || version.isBlank()) throw new IllegalArgumentException("请先预览补派范围");
        return process(flowId, version);
    }

    private Preview process(long flowId, String version) {
        var operator = operators.current();
        if (operator.userId() == null || operator.roles() == null || !operator.roles().contains("ROLE_ADMIN")) {
            throw new IllegalArgumentException("仅管理员可以补派历史审批节点");
        }
        // Never rebuild a route from a new revision. Only fill a missing identity on an unchanged step.
        var rows = jdbc.query("""
                SELECT a.application_id,a.application_no,a.approval_round,s.route_order,s.dept_id,
                       f.user_id,f.step_id,s.route_status,CONCAT(s.step_name,' · ',d.dept_name,' → ',u.real_name)
                  FROM pending_product_application a
                  JOIN pending_product_approval_route_step s ON s.application_id=a.application_id
                       AND s.approval_round=a.approval_round
                  JOIN approval_flow af ON af.flow_id=s.flow_id AND af.deleted=0 AND af.status=1
                       AND af.feature_code=s.feature_code AND af.node_code=s.node_code
                  LEFT JOIN approval_flow_step f ON f.flow_id=s.flow_id AND f.status=1
                       AND f.step_order=s.source_step_order AND f.step_name=s.step_name
                       AND f.dept_id=s.dept_id AND f.approver_type=s.approver_type
                       AND f.allow_self_approve=s.allow_self_approve AND f.data_scope=s.data_scope
                       AND f.min_approvals=s.min_approvals AND f.min_approvals=1
                       AND (s.allow_self_approve=1 OR f.user_id<>a.submit_by)
                  LEFT JOIN sys_user u ON u.user_id=f.user_id
                  LEFT JOIN sys_dept d ON d.dept_id=s.dept_id
                 WHERE s.flow_id=? AND s.feature_code IN ('pending-product-catalog','batch-price-adjustment')
                   AND s.route_status IN ('pending','waiting') AND s.approver_type='dept_manager'
                   AND s.user_id IS NULL AND a.approval_status REGEXP '^pending_step_[0-9]+$'
                 ORDER BY a.application_id,s.route_order
                """ + (version == null ? "" : " FOR UPDATE"),
                (rs,i) -> new Target(rs.getLong(1),rs.getString(2),rs.getInt(3),rs.getInt(4),rs.getLong(5),
                        rs.getLong(6),rs.getLong(7),rs.getString(8),rs.getString(9)), flowId);
        Map<Long, Boolean> valid = new HashMap<>();
        List<Target> targets = rows.stream().filter(t -> t.user > 0 && valid.computeIfAbsent(t.step,
                k -> routes.eligibleManager(t.user, t.dept))).toList();
        String digest;
        try {
            digest = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(targets.toString().getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
        if (version != null) {
            if (!version.equals(digest)) throw new IllegalArgumentException("审批节点或负责人已变化，请重新预览");
            for (Target t : targets) {
                int changed = jdbc.update("""
                        UPDATE pending_product_approval_route_step SET user_id=?
                         WHERE application_id=? AND approval_round=? AND route_order=? AND flow_id=?
                           AND dept_id=? AND user_id IS NULL AND route_status=? AND approver_type='dept_manager'
                        """, t.user,t.id,t.round,t.order,flowId,t.dept,t.status);
                if (changed != 1) throw new IllegalArgumentException("节点已变化，补派已撤销，请重新预览");
                audit.record("pending_product_application","assign_manager",t.id,t.no,
                        "历史空负责人补派，轮次 " + t.round + "，节点 " + t.order + "，配置步骤 " + t.step + "，用户 ID " + t.user);
            }
        }
        int pending = (int) targets.stream().filter(t -> "pending".equals(t.status)).count();
        return new Preview(pending,targets.size()-pending,rows.size()-targets.size(),
                targets.stream().map(Target::label).distinct().toList(),digest);
    }
}
