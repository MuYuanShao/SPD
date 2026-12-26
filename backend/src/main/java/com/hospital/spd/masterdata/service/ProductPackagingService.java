package com.hospital.spd.masterdata.service;

import com.hospital.spd.common.service.AuditLogService;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.*;

@Service
public class ProductPackagingService {
    public record Level(String unit,int factor,List<String> barcodes) {}
    public record Change(String deptCode,long expectedVersion,String reason,boolean allowPartial,List<Level> levels) {}
    private final JdbcTemplate db;
    private final AuditLogService audit;
    public ProductPackagingService(JdbcTemplate db, AuditLogService audit) {
        this.db=db;
        this.audit=audit;
    }

    private Map<String,Object> product(String code,boolean lock) {
        var rows=db.queryForList("""
                SELECT product_id,unit,purchase_price FROM product WHERE product_code=? AND deleted=0
                """+(lock?" FOR UPDATE":""),code);
        if(rows.size()!=1) throw new IllegalArgumentException("未找到唯一的医院目录商品");
        return rows.get(0);
    }

    private long dept(String code) {
        if(code==null || code.isBlank()) return 0;
        var ids=db.queryForList("SELECT dept_id FROM sys_dept WHERE dept_code=? AND deleted=0 AND status=1",Long.class,code.trim());
        if(ids.size()!=1) throw new IllegalArgumentException("科室不存在或已停用");
        return ids.get(0);
    }

    private static String required(String value,int limit,String name) {
        if(value==null || value.isBlank() || value.trim().length()>limit || value.chars().anyMatch(Character::isISOControl))
            throw new IllegalArgumentException(name+"不能为空、超长或包含控制字符");
        return value.trim();
    }

    @Transactional
    public Map<String,Object> save(String productCode,Change change) {
        String reason=required(change.reason(),300,"变更原因");
        var levels=change.levels();
        if(levels==null || levels.isEmpty() || levels.size()>6) throw new IllegalArgumentException("请配置1至6级包装");
        var product=product(productCode,true);
        Object id=product.get("product_id");
        long scope=dept(change.deptCode());
        var active=db.queryForList("""
                SELECT version_no FROM factory_pack_version WHERE product_id=? AND scope_id=? AND active_key=1 FOR UPDATE
                """,Integer.class,id,scope);
        int version=active.isEmpty()?0:active.get(0);
        if(version!=change.expectedVersion()) throw new IllegalArgumentException("包装版本已变化，请刷新后重试");
        var units=new HashSet<String>();
        var codes=new TreeSet<String>();
        long base=1;
        for(int i=0;i<levels.size();i++) {
            Level level=levels.get(i);
            if(level==null || !units.add(required(level.unit(),64,"包装单位")))
                throw new IllegalArgumentException("包装单位不能重复");
            if(i==0 ? level.factor()!=1 || !level.unit().trim().equals(product.get("unit")) : level.factor()<2)
                throw new IllegalArgumentException("首层必须与最小单位一致且系数为1，上层倍数至少为2");
            if(base>Integer.MAX_VALUE/level.factor()) throw new IllegalArgumentException("累计换算数量超限");
            base*=level.factor();
            if(level.barcodes()==null || level.barcodes().isEmpty() || level.barcodes().size()>10)
                throw new IllegalArgumentException("每层需配置1至10个条码");
            for(String barcode:level.barcodes()) {
                if(!codes.add(required(barcode,128,"条码"))) throw new IllegalArgumentException("同版本内条码不能重复");
            }
        }
        // Serialize concurrent assignments across products, always locking codes in the same order.
        for(String code:codes) {
            db.update("""
                    INSERT INTO factory_pack_code_owner(barcode,product_id) VALUES(?,?)
                    ON DUPLICATE KEY UPDATE barcode=barcode
                    """,code,id);
            if(((Number)id).longValue()!=db.queryForObject("SELECT product_id FROM factory_pack_code_owner WHERE barcode=? FOR UPDATE",Long.class,code))
                throw new IllegalArgumentException("条码已被其他商品使用");
        }
        db.update("UPDATE factory_pack_version SET active=0 WHERE product_id=? AND scope_id=? AND active_key=1",id,scope);
        db.update("""
                INSERT INTO factory_pack_version(product_id,dept_id,version_no,allow_partial,unit,unit_price,reason)
                VALUES(?,?,?,?,?,?,?)
                """,id,scope==0?null:scope,version+1,change.allowPartial(),product.get("unit"),price(product.get("purchase_price")),reason);
        long versionId=db.queryForObject("SELECT LAST_INSERT_ID()",Long.class);
        base=1;
        int ordinal=0;
        for(Level level:levels) {
            base*=level.factor();
            db.update("INSERT INTO factory_pack_level(version_id,ordinal_no,unit,factor,base_qty) VALUES(?,?,?,?,?)",
                    versionId,++ordinal,level.unit().trim(),level.factor(),base);
            long levelId=db.queryForObject("SELECT LAST_INSERT_ID()",Long.class);
            for(String code:level.barcodes()) db.update("INSERT INTO factory_pack_code(level_id,barcode) VALUES(?,?)",levelId,code.trim());
        }
        audit.record("factory_packaging","publish",versionId,productCode,reason);
        return Map.of("versionId",versionId,"versionNo",version+1);
    }

    private static BigDecimal price(Object value) {
        if(!(value instanceof BigDecimal p) || p.signum()<0) throw new IllegalArgumentException("缺少有效最小单位采购单价");
        return p.setScale(6,RoundingMode.HALF_UP);
    }

    @Transactional(readOnly=true)
    public Map<String,Object> list(String code) {
        var p=product(code,false);
        var versions=db.queryForList("""
                SELECT v.version_id AS versionId,v.version_no AS versionNo,COALESCE(d.dept_code,'') AS deptCode,
                       COALESCE(d.dept_name,'全院') AS deptName,v.active,v.allow_partial AS allowPartial,
                       v.created_at AS createdAt,v.reason,v.unit,v.unit_price AS unitPrice
                  FROM factory_pack_version v LEFT JOIN sys_dept d ON d.dept_id=v.dept_id
                 WHERE v.product_id=? ORDER BY v.version_id DESC
                """,p.get("product_id"));
        attachLevels(db,versions);
        var result=new LinkedHashMap<String,Object>();
        result.put("unit",p.get("unit"));
        result.put("unitPrice",p.get("purchase_price"));
        result.put("versions",versions);
        result.put("departments",db.queryForList("SELECT dept_code AS deptCode,dept_name AS deptName FROM sys_dept WHERE deleted=0 AND status=1 ORDER BY dept_name"));
        return result;
    }

    private static void attachLevels(JdbcTemplate db,List<Map<String,Object>> versions) {
        if(versions.isEmpty()) return;
        Map<Long,List<Map<String,Object>>> groups=new HashMap<>();
        for(var version:versions) {
            version.put("allowPartial",truth(version.get("allowPartial")));
            if(version.containsKey("active")) version.put("active",truth(version.get("active")));
            version.put("levels",groups.computeIfAbsent(num(version,"versionId"),ignored->new ArrayList<>()));
        }
        String marks=String.join(",",Collections.nCopies(groups.size(),"?"));
        var rows=db.queryForList("""
                SELECT l.version_id,l.level_id,l.unit,l.factor,l.base_qty,c.barcode
                  FROM factory_pack_level l JOIN factory_pack_code c USING(level_id)
                 WHERE l.version_id IN (""" + marks + ") ORDER BY l.version_id,l.ordinal_no,c.barcode",groups.keySet().toArray());
        Map<Long,List<String>> codes=new HashMap<>();
        for(var row:rows) {
            long level=num(row,"level_id");
            if(!codes.containsKey(level)) {
                codes.put(level,new ArrayList<>());
                groups.get(num(row,"version_id")).add(Map.of("unit",row.get("unit"),"factor",row.get("factor"),
                        "baseQty",row.get("base_qty"),"barcodes",codes.get(level)));
            }
            codes.get(level).add((String)row.get("barcode"));
        }
    }

    private static boolean truth(Object value) {
        return Boolean.TRUE.equals(value) || value instanceof Number n && n.intValue()==1;
    }

    private static long num(Map<String,Object> row,String field) {
        return ((Number)row.get(field)).longValue();
    }

    /** Only enrich the authorized, paginated department catalog. */
    public static void enrich(JdbcTemplate db,long deptId,List<Map<String,Object>> products) {
        if(products.isEmpty()) return;
        List<Object> args=new ArrayList<>();
        args.add(deptId);
        for(var product:products) if(product.get("productId") instanceof Number id) args.add(id);
        if(args.size()==1) return;
        var versions=db.queryForList("""
                SELECT v.product_id,v.version_id AS versionId,v.version_no AS versionNo,v.allow_partial AS allowPartial,v.unit
                FROM factory_pack_version v WHERE v.active_key=1 AND v.scope_id IN (0,?)
                  AND v.product_id IN (""" + String.join(",",Collections.nCopies(args.size()-1,"?")) + ") ORDER BY v.scope_id",args.toArray());
        attachLevels(db,versions);
        Map<Long,Map<String,Object>> byProduct=new HashMap<>();
        for(var version:versions) byProduct.put(num(version,"product_id"),version);
        for(var product:products) {
            if(!(product.get("productId") instanceof Number id)) continue;
            var version=byProduct.get(id.longValue());
            if(version!=null && Objects.equals(version.get("unit"),product.get("baseUnit"))) product.put("factoryPackaging",version);
        }
    }

    private static Map<String,Object> resolve(JdbcTemplate db,long product,long scope,String barcode,Long historical,boolean lock) {
        var rows=db.queryForList("""
                SELECT v.version_id,v.version_no,v.unit,v.unit_price,v.allow_partial,v.scope_id,l.level_id,l.base_qty,l.unit AS pack_unit
                  FROM factory_pack_version v JOIN factory_pack_level l USING(version_id)
                  JOIN factory_pack_code c ON c.level_id=l.level_id
                 WHERE v.product_id=? AND c.barcode=? AND v.version_id=
                """+(historical==null ? """
                   (SELECT version_id FROM factory_pack_version WHERE product_id=? AND scope_id IN (0,?) AND active_key=1
                     ORDER BY scope_id DESC LIMIT 1
                """+(lock?" FOR SHARE) FOR SHARE":")"):"?"),
                historical==null?new Object[]{product,barcode,product,scope}:new Object[]{product,barcode,historical});
        if(rows.size()!=1) throw new IllegalArgumentException("当前包装版本未找到此条码，请核对商品及科室");
        return rows.get(0);
    }

    private static void checkQty(Map<String,Object> row,long quantity) {
        if(quantity<1 || quantity>Integer.MAX_VALUE) throw new IllegalArgumentException("换算数量超限");
        if(!truth(row.get("allow_partial")) && quantity%num(row,"base_qty")!=0)
            throw new IllegalArgumentException("该包装不允许非整包申领");
    }

    @Transactional(readOnly=true)
    public Map<String,Object> convert(String productCode,String deptCode,String barcode,Long quantity,Long versionId) {
        var p=product(productCode,false);
        long scope=dept(deptCode);
        var row=resolve(db,num(p,"product_id"),scope,required(barcode,128,"条码"),versionId,false);
        if(versionId==null && !Objects.equals(row.get("unit"),p.get("unit"))) throw new IllegalArgumentException("最小单位已变更，请更新包装");
        long actual=quantity==null?num(row,"base_qty"):quantity;
        checkQty(row,actual);
        BigDecimal price=price(versionId==null?p.get("purchase_price"):row.get("unit_price"));
        String applied=num(row,"scope_id")==0?"":db.queryForObject("SELECT dept_code FROM sys_dept WHERE dept_id=?",String.class,row.get("scope_id"));
        return Map.of("unit",row.get("unit"),"baseQty",row.get("base_qty"),"quantity",actual,"unitPrice",price,
                "amount",price.multiply(BigDecimal.valueOf(actual)).setScale(2,RoundingMode.HALF_UP),
                "versionNo",row.get("version_no"),"deptCode",applied,"packageUnit",row.get("pack_unit"));
    }

    public static Long validateLine(JdbcTemplate db,Map<String,Object> product,long deptId,String barcode,long version,BigDecimal qty) {
        var row=resolve(db,num(product,"productId"),deptId,required(barcode,128,"条码"),null,true);
        if(num(row,"version_id")!=version || !Objects.equals(product.get("unit"),row.get("unit")))
            throw new IllegalArgumentException("包装版本已变更，请刷新科室目录");
        if(qty.stripTrailingZeros().scale()>0 || qty.signum()<=0 || qty.compareTo(BigDecimal.valueOf(Integer.MAX_VALUE))>0)
            throw new IllegalArgumentException("包装数量须为有效正整数");
        checkQty(row,qty.longValueExact());
        return num(row,"level_id");
    }
}
