package com.hospital.spd.system.service;

import com.hospital.spd.common.service.AuditLogService;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.*;
import java.util.*;

@Service
public class InsuranceSyncService {
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    private static final String CONFIG = """
            SELECT enabled, folder, frequency, run_time AS runTime, notify_admin AS notifyAdmin,
                   CAST(last_scheduled AS CHAR) AS lastScheduled
              FROM insurance_sync_config WHERE singleton=1
            """;
    private final JdbcTemplate db;
    private final InsuranceDictionaryService dictionary;
    private final InsuranceSyncSource source;
    private final SystemNoticeService notices;
    private final AuditLogService audit;

    public InsuranceSyncService(JdbcTemplate db, InsuranceDictionaryService dictionary, InsuranceSyncSource source,
                                SystemNoticeService notices, AuditLogService audit) {
        this.db = db;
        this.dictionary = dictionary;
        this.source = source;
        this.notices = notices;
        this.audit = audit;
    }

    public record Settings(boolean enabled, String folder, String frequency, String runTime, boolean notifyAdmin) {}
    public record Result(String outcome, String detail, Long batchId) {}

    public Map<String,Object> settings(int page) {
        if (page < 1 || page > 100000) throw new IllegalArgumentException("页码不正确");
        return Map.of("config",db.queryForMap(CONFIG),"root",source.rootDirectory(),
                "total",db.queryForObject("SELECT COUNT(*) FROM insurance_sync_log",Long.class),
                "page",page,"size",10,"rows",db.queryForList("""
                        SELECT id, DATE_FORMAT(executed_at,'%Y-%m-%d %H:%i:%s') AS executedAt,
                               trigger_type AS triggerType, operator_name AS operatorName, file_name AS fileName,
                               batch_id AS batchId, outcome, detail
                          FROM insurance_sync_log ORDER BY id DESC LIMIT 10 OFFSET ?
                        """,(page-1)*10));
    }

    @Transactional
    public void save(Settings settings) {
        InsuranceDirectorySource.validateFolder(settings.folder());
        if (settings.frequency()==null || !Set.of("daily","weekly","monthly").contains(settings.frequency())
                || settings.runTime()==null || !settings.runTime().matches("([01][0-9]|2[0-3]):[0-5][0-9]"))
            throw new IllegalArgumentException("请选择执行周期和有效时间");
        db.update("""
                UPDATE insurance_sync_config SET enabled=?, folder=?, frequency=?, run_time=?, notify_admin=?
                 WHERE singleton=1
                """,settings.enabled(),settings.folder(),settings.frequency(),settings.runTime(),settings.notifyAdmin());
        audit.record("insurance_dictionary","sync_settings",1L,"sync",settings.toString());
    }

    static boolean due(Map<String,Object> cfg, LocalDateTime now) {
        LocalDate day = now.toLocalDate();
        if (!Integer.valueOf(1).equals(cfg.get("enabled")) || day.toString().equals(cfg.get("lastScheduled"))
                || now.toLocalTime().isBefore(LocalTime.parse((String)cfg.get("runTime")))) return false;
        return switch (cfg.get("frequency").toString()) {
            case "daily" -> true;
            case "weekly" -> day.getDayOfWeek() == DayOfWeek.MONDAY;
            case "monthly" -> day.getDayOfMonth() == 1;
            default -> false;
        };
    }

    @Scheduled(cron="0 * * * * *",zone="Asia/Shanghai")
    @Transactional
    public void scheduled() { run(true, LocalDateTime.now(ZONE)); }

    @Transactional
    public Result manual() { return run(false, LocalDateTime.now(ZONE)); }

    Result run(boolean scheduled, LocalDateTime now) {
        var configs = db.queryForList(CONFIG + " FOR UPDATE SKIP LOCKED");
        if (configs.isEmpty()) {
            if (scheduled) return null;
            throw new IllegalArgumentException("已有同步任务执行中，请稍后查看日志");
        }
        var config = configs.get(0);
        if (scheduled) {
            if (!due(config,now)) return null;
            db.update("UPDATE insurance_sync_config SET last_scheduled=? WHERE singleton=1",now.toLocalDate());
        }
        String filename = "";
        Result result;
        try {
            var file = source.latest((String)config.get("folder"),now.toLocalDate());
            if (file.isEmpty()) result = new Result("无文件","目录中没有可导入的工作簿",null);
            else {
                filename = file.get().name();
                var stage = dictionary.stageSync(file.get());
                long id = ((Number)stage.get("id")).longValue();
                if (Boolean.TRUE.equals(stage.get("existing"))) result = new Result("已跳过","文件内容已导入",id);
                else {
                    var batch = db.queryForMap("SELECT conflicts,reference_only FROM insurance_dictionary_batch WHERE id=?",id);
                    if (((Number)batch.get("conflicts")).intValue()>0) result = new Result("冲突","存在编码冲突，请核对后重新导入",id);
                    else if (((Number)batch.get("reference_only")).intValue()!=0) result = new Result("仅参考","历史参考批次不可发布",id);
                    else result = new Result("待复核","已生成差异预览，请核对后人工发布",id);
                }
            }
        } catch (Exception e) {
            LoggerFactory.getLogger(getClass()).warn("医保分类目录同步失败",e);
            String reason = e instanceof IllegalArgumentException ? e.getMessage() : "读取或暂存失败，请检查文件及服务日志";
            if (reason == null || reason.length()>480) reason = "工作簿校验失败，请核对格式";
            result = new Result("失败",reason,null);
        }
        db.update("""
                INSERT INTO insurance_sync_log(trigger_type,operator_name,file_name,batch_id,outcome,detail)
                VALUES (?,?,?,?,?,?)
                """,scheduled?"定时":"手动",audit.currentOperator().username(),filename,result.batchId(),result.outcome(),result.detail());
        if (Integer.valueOf(1).equals(config.get("notifyAdmin")) && !Set.of("已跳过","无文件").contains(result.outcome())) {
            notices.notifyDictionaryAdmins("医保耗材分类同步 · " + result.outcome(),
                    (result.batchId()==null?"":"批次 #"+result.batchId()+"。") + result.detail()
                            + "。请在系统管理 → 字段管理 → 医保耗材分类字典中查看。");
        }
        return result;
    }
}
