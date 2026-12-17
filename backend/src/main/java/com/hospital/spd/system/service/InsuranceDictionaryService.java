package com.hospital.spd.system.service;

import com.hospital.spd.common.service.AuditLogService;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.time.LocalDate;
import java.util.*;

@Service
public class InsuranceDictionaryService {
    public static final List<String> KEYS = List.of(
            "insuranceClassCode",
            "insuranceCategoryCode",
            "insuranceCategory1",
            "insuranceCategory2",
            "insuranceCategory3",
            "insuranceGenericCode",
            "insuranceGenericName",
            "insuranceMaterialCode",
            "insuranceMaterial",
            "insuranceSpecCode",
            "insuranceSpec");
    public static final String BATCH = "insuranceBatch";
    private static final String COLUMNS = String.join(",", KEYS);
    private static final String CURRENT = "SELECT batch_id FROM insurance_dictionary_current WHERE singleton=1";
    private static final Set<Integer> LEVELS = Set.of(3,5,7,10,12,15);
    private final JdbcTemplate db;
    private final AuditLogService audit;

    public InsuranceDictionaryService(JdbcTemplate db, AuditLogService audit) {
        this.db = db;
        this.audit = audit;
    }

    @Transactional
    public Map<String,Object> stage(MultipartFile file, String source, LocalDate date) throws IOException {
        if (file.isEmpty() || file.getSize() > 20_000_000 || date.isAfter(LocalDate.now()))
            throw new IllegalArgumentException("请填写有效维护日期并选择20MB以内的工作簿");
        if (source == null || source.isBlank()) {
            String name = Objects.toString(file.getOriginalFilename(), "").replace('\\', '/');
            source = name.substring(name.lastIndexOf('/') + 1).strip();
            if (source.isBlank()) source = "导入工作簿";
            if (source.codePointCount(0, source.length()) > 200)
                source = source.substring(0, source.offsetByCodePoints(0, 200));
        } else if (source.length() > 200) {
            throw new IllegalArgumentException("来源不能超过200字");
        }
        return stageBytes(file.getBytes(), source, date, false);
    }

    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.NESTED)
    public Map<String,Object> stageSync(InsuranceSyncSource.Input input) {
        return stageBytes(input.bytes(), input.name(), input.date(), true);
    }

    private Map<String,Object> stageBytes(byte[] bytes, String source, LocalDate date, boolean automatic) {
        String hash = InsuranceWorkbook.hash(bytes);
        if (automatic) {
            var prior = db.queryForList("SELECT id FROM insurance_dictionary_batch WHERE file_hash=? ORDER BY id DESC LIMIT 1",Long.class,hash);
            if (!prior.isEmpty()) return Map.of("id",prior.get(0),"existing",true);
        }
        var parsed = InsuranceWorkbook.parse(bytes, date);
        long base = db.queryForObject(CURRENT + " FOR UPDATE", Long.class);
        var existing = db.queryForList("SELECT id FROM insurance_dictionary_batch WHERE file_hash=? AND (base_id=? OR id=?) ORDER BY id DESC LIMIT 1",
                Long.class, hash, base, base);
        if (!existing.isEmpty()) return Map.of("id", existing.get(0), "existing", true);
        db.update("""
                INSERT INTO insurance_dictionary_batch(source_name, maintained_on, file_hash, base_id, imported_by, duplicates, conflicts, reference_only)
                VALUES (?,?,?,?,?,?,?,?)
                """, source.strip(), date, hash, base, audit.currentOperator().username(), parsed.duplicates(),
                parsed.conflicts().size(), parsed.referenceOnly());
        long id = db.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
        var previous = new HashMap<String,InsuranceWorkbook.Entry>();
        db.query("SELECT " + COLUMNS + ",enabled FROM insurance_dictionary_entry WHERE batch_id=?", rs -> {
            List<String> values = new ArrayList<>();
            for (String key : KEYS) values.add(rs.getString(key));
            previous.put(values.get(0), new InsuranceWorkbook.Entry(values, rs.getBoolean("enabled")));
        }, base);
        List<Object[]> rows = new ArrayList<>();
        parsed.entries().forEach((code, entry) -> {
            var old = previous.remove(code);
            String kind = parsed.conflicts().contains(code) ? "冲突" : !entry.enabled() ? "明确停用"
                    : old == null ? "新增" : old.equals(entry) ? "未变" : "内容变更";
            rows.add(parameters(id, entry, kind));
        });
        previous.values().forEach(entry -> rows.add(parameters(id, entry, "本批未覆盖")));
        for (int i = 0; i < rows.size(); i += 400)
            db.batchUpdate("INSERT INTO insurance_dictionary_entry(batch_id," + COLUMNS + ",enabled,change_kind) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                    rows.subList(i, Math.min(rows.size(), i+400)));
        // An increment may rename a parent while omitting siblings from the old batch.
        // Block ambiguous paths across the effective snapshot as well as inside the file.
        if (base != 0 && !previous.isEmpty()) {
            var ambiguous = db.queryForList("""
                    SELECT 1 FROM insurance_dictionary_entry WHERE batch_id=? AND enabled=1
                     GROUP BY LEFT(insuranceClassCode,3) HAVING COUNT(DISTINCT insuranceCategory1)>1
                    UNION ALL SELECT 1 FROM insurance_dictionary_entry WHERE batch_id=? AND enabled=1
                     GROUP BY LEFT(insuranceClassCode,5) HAVING COUNT(DISTINCT insuranceCategory2)>1
                    UNION ALL SELECT 1 FROM insurance_dictionary_entry WHERE batch_id=? AND enabled=1
                     GROUP BY LEFT(insuranceClassCode,7) HAVING COUNT(DISTINCT insuranceCategory3)>1
                    UNION ALL SELECT 1 FROM insurance_dictionary_entry WHERE batch_id=? AND enabled=1
                     GROUP BY LEFT(insuranceClassCode,10) HAVING COUNT(DISTINCT insuranceGenericName)>1
                    UNION ALL SELECT 1 FROM insurance_dictionary_entry WHERE batch_id=? AND enabled=1
                     GROUP BY LEFT(insuranceClassCode,12) HAVING COUNT(DISTINCT insuranceMaterial)>1
                    """, id,id,id,id,id);
            if (!ambiguous.isEmpty()) db.update("UPDATE insurance_dictionary_batch SET conflicts=conflicts+? WHERE id=?",
                    ambiguous.size(),id);
        }
        audit.record("insurance_dictionary", "stage", id, hash, "暂存医保分类 " + parsed.entries().size() + " 条");
        return Map.of("id", id, "existing", false);
    }

    private static Object[] parameters(long id, InsuranceWorkbook.Entry entry, String kind) {
        List<Object> row = new ArrayList<>();
        row.add(id);
        row.addAll(entry.values());
        row.add(entry.enabled());
        row.add(kind);
        return row.toArray();
    }

    @Transactional(readOnly = true)
    public Map<String,Object> batches() {
        return Map.of("active", db.queryForObject(CURRENT, Long.class), "rows", db.queryForList("""
                SELECT id, source_name AS source, maintained_on AS maintained, file_hash AS fileHash, base_id AS baseId,
                       imported_by AS importer, imported_at AS importedAt, duplicates, conflicts, reference_only AS referenceOnly,
                       published_at AS publishedAt, published_by AS publisher
                  FROM insurance_dictionary_batch ORDER BY id DESC
                """));
    }

    @Transactional
    public Map<String,Object> activate(long id, long expected, boolean rollback, String review) {
        if (review == null || review.isBlank() || review.length() > 200)
            throw new IllegalArgumentException("请填写来源及覆盖范围签核依据或回滚原因");
        long current = db.queryForObject(CURRENT + " FOR UPDATE", Long.class);
        if (expected != current || current == id) throw new IllegalArgumentException("当前版本已变化，请刷新");
        var batch = db.queryForList("SELECT * FROM insurance_dictionary_batch WHERE id=? FOR UPDATE", id);
        if (batch.isEmpty()) throw new IllegalArgumentException("字典批次不存在");
        var b = batch.get(0);
        if (((Number)b.get("conflicts")).intValue() > 0 || ((Number)b.get("reference_only")).intValue() != 0)
            throw new IllegalArgumentException("参考数据或冲突批次不能发布");
        if (rollback) {
            if (b.get("published_at") == null || id >= current) throw new IllegalArgumentException("只能回滚至已发布的历史批次");
        } else {
            if (((Number)b.get("base_id")).longValue() != current) throw new IllegalArgumentException("差异基准已变化，请重新暂存");

            if (current != 0 && db.queryForObject("SELECT maintained_on > ? FROM insurance_dictionary_batch WHERE id=?",
                    Boolean.class,b.get("maintained_on"),current))
                throw new IllegalArgumentException("新批次维护日期早于当前版本，请核实来源");
            if (db.queryForObject("SELECT COUNT(*) FROM insurance_dictionary_entry WHERE batch_id=? AND enabled=1", Long.class,id) == 0)
                throw new IllegalArgumentException("没有有效条目，无法发布");
            db.update("UPDATE insurance_dictionary_batch SET published_at=NOW(),published_by=? WHERE id=?", audit.currentOperator().username(),id);
        }
        db.update("UPDATE insurance_dictionary_current SET batch_id=? WHERE singleton=1", id);
        audit.record("insurance_dictionary", rollback ? "rollback" : "publish", id, String.valueOf(id), current + " → " + id + " " + review);
        return Map.of("active",id);
    }

    @Transactional(readOnly = true)
    public Map<String,Object> search(Long preview, int level, String prefix, String keyword, int page, String kind, Long version) {
        return query(preview,level,prefix,keyword,page,kind,version,false);
    }

    @Transactional(readOnly = true)
    public Map<String,Object> trial(long id, int level, String prefix, String keyword, int page) {
        if (db.queryForList("SELECT id FROM insurance_dictionary_batch WHERE id=? AND conflicts=0",id).isEmpty())
            throw new IllegalArgumentException("批次不存在或有冲突，无法试选");
        return query(id,level,prefix,keyword,page,"",null,true);
    }

    private Map<String,Object> query(Long preview, int level, String prefix, String keyword, int page, String kind, Long version, boolean trial) {
        if (!LEVELS.contains(level) || page < 1 || page > 100000 || keyword.length() > 120 ||
                (!prefix.isEmpty() && (!prefix.matches("C[0-9]{2,14}") || !LEVELS.contains(prefix.length()) || prefix.length() > level)))
            throw new IllegalArgumentException("分类查询条件无效");
        long batch = preview == null ? db.queryForObject(CURRENT, Long.class) : preview;
        if (preview == null && version != null && version != batch)
            throw new IllegalArgumentException("医保字典版本已切换，请重新选择");
        String where = " WHERE batch_id=? AND insuranceClassCode LIKE ?";
        List<Object> args = new ArrayList<>(List.of(batch, prefix + "%"));
        if (preview == null || trial) where += " AND enabled=1";
        if (preview != null && !kind.isBlank()) {
            where += " AND change_kind=?";
            args.add(kind);
        }
        if (!keyword.isBlank()) {
            where += " AND LOCATE(?,CONCAT_WS(' '," + COLUMNS + "))>0";
            args.add(keyword.strip());
        }
        String group = "LEFT(insuranceClassCode," + level + ")";
        long total = db.queryForObject("SELECT COUNT(DISTINCT " + group + ") FROM insurance_dictionary_entry" + where, Long.class, args.toArray());
        args.add((page-1)*30);
        String sql = "SELECT e.* FROM insurance_dictionary_entry e JOIN (SELECT MIN(insuranceClassCode) AS representative FROM insurance_dictionary_entry"
                + where + " GROUP BY " + group + " ORDER BY representative LIMIT 30 OFFSET ?) g ON e.insuranceClassCode=g.representative WHERE e.batch_id=? ORDER BY e.insuranceClassCode";
        args.add(batch);
        var rows = db.queryForList(sql,args.toArray());
        Map<String,Object> result = new LinkedHashMap<>(Map.of("batch",batch,"rows",rows,"total",total,"page",page,"size",30));
        if (preview != null && !trial) {
            result.put("summary", db.queryForList("SELECT change_kind AS kind, COUNT(*) AS amount FROM insurance_dictionary_entry WHERE batch_id=? GROUP BY change_kind",batch));
            result.put("before", db.queryForList("""
                    SELECT old.* FROM insurance_dictionary_entry old
                    JOIN insurance_dictionary_batch b ON b.base_id=old.batch_id
                    WHERE b.id=? AND old.insuranceClassCode IN (
                    """ + String.join(",", Collections.nCopies(Math.max(rows.size(),1), "?")) + ")",
                    beforeArgs(batch, rows)));
        }
        return result;
    }

    private Object[] beforeArgs(long id, List<Map<String,Object>> rows) {
        List<Object> params = new ArrayList<>(List.of(id));
        for (var row : rows) params.add(row.get(KEYS.get(0)));
        if (rows.isEmpty()) params.add("");
        return params.toArray();
    }

    private static String medicalPrefix(String value) {
        if (value.length() < 15 || value.length() > 80 || !value.substring(0,15).matches("C[0-9]{14}"))
            throw new IllegalArgumentException("商品医保编码须为15至80位，前15位应为C加14位数字");
        return value.substring(0,15);
    }

    /** Complete code-only submissions (including imports) from a single enabled entry. */
    public static void fillFromMedicalCode(JdbcTemplate db, Map<String,String> fields) {
        String medical = fields.get("medicalInsuranceCode");
        if (medical == null || medical.isBlank()) return;
        String prefix = medicalPrefix(medical);
        if (!fields.getOrDefault(BATCH, "").isBlank()) return;
        long active = db.queryForObject(CURRENT + " FOR SHARE", Long.class);
        if (active == 0) throw new IllegalArgumentException("暂无生效医保分类字典，请先在字段管理中发布");
        var rows = db.queryForList("SELECT " + COLUMNS + " FROM insurance_dictionary_entry WHERE batch_id=? AND insuranceClassCode=? AND enabled=1",active,prefix);
        if (rows.size()!=1) throw new IllegalArgumentException("医保编码前15位未匹配到有效分类，请核对编码");
        for (String key : KEYS) {
            String expected = (String) rows.get(0).get(key);
            if (!fields.getOrDefault(key,"").isBlank() && !expected.equals(fields.get(key)))
                throw new IllegalArgumentException("医保编码与所填分类信息不一致");
            fields.put(key,expected);
        }
        fields.put(BATCH,String.valueOf(active));
    }

    public static void validate(JdbcTemplate db, Map<String,String> fields) {
        if (fields == null) return;
        String code = fields.get(KEYS.get(0));
        String version = fields.get(BATCH);
        String medical = fields.get("medicalInsuranceCode");
        if (medical != null && !medical.isBlank() && !medicalPrefix(medical).equals(code))
            throw new IllegalArgumentException("商品医保编码前15位与医保分类代码不一致");
        if ((code == null || code.isBlank()) && (version == null || version.isBlank())) {
            if (KEYS.stream().filter(k -> !k.startsWith("insuranceCategory") || k.equals("insuranceCategoryCode"))
                    .filter(k -> !k.equals("insuranceMaterial")).anyMatch(k -> !Objects.toString(fields.get(k),"").isBlank()))
                throw new IllegalArgumentException("请选定完整的15位医保分类码");
            return;
        }
        long active = db.queryForObject(CURRENT + " FOR SHARE", Long.class);
        if (active == 0 || !String.valueOf(active).equals(version))
            throw new IllegalArgumentException("医保分类批次已失效，请重新选择");
        var rows = db.queryForList("SELECT " + COLUMNS + " FROM insurance_dictionary_entry WHERE batch_id=? AND insuranceClassCode=? AND enabled=1",active,code);
        if (rows.size()!=1 || KEYS.stream().anyMatch(k -> !Objects.equals(fields.get(k), rows.get(0).get(k))))
            throw new IllegalArgumentException("医保分类已停用或组合不匹配，请重新选择完整分类");
    }
}
