package com.hospital.spd.common;

import java.util.Set;
import java.util.regex.Pattern;

/**
 * Normalises text fields before write commands persist them.
 *
 * 【产品约束】用户输入里出现空格 / 换行**不是错误**：
 * 之前这里会直接抛出「不支持空格及换行符存在！」，
 * 导致用户什么都没填错也保存失败。现在改为：
 *   - 普通文本字段：清洗掉全部空白后再落库；
 *   - CSV 导入行：仍然校验引号配对（结构损坏必须报错）。
 */
public final class WriteFieldWhitespace {
    private static final Pattern WHITESPACE = Pattern.compile("(?U)[\\s\\uFEFF]");
    private static final Set<String> WRITE_METHODS = Set.of("POST", "PUT", "PATCH", "DELETE");
    /**
     * 凭据字段：不参与空白清洗。
     * 密码里的空格是有意义的（用户可能设置「abcd 1234」），
     * 静默改写会让「设置的」和「生效的」不一致，属于安全问题。
     */
    private static final Set<String> CREDENTIAL_FIELDS = Set.of(
            "password", "newPassword", "oldPassword", "currentPassword", "confirmPassword",
            "newpassword", "oldpassword", "currentpassword", "confirmpassword");

    private WriteFieldWhitespace() {}

    /** 字段名是否是凭据字段（不参与清洗）。 */
    public static boolean isCredentialField(String name) {
        return name != null && CREDENTIAL_FIELDS.contains(name);
    }

    /**
     * 去掉字符串里的全部空白（含换行、全角空格、BOM）。
     * null 原样返回。
     */
    public static String sanitize(String value) {
        if (value == null) return null;
        if (!containsWhitespace(value)) return value;
        return WHITESPACE.matcher(value).replaceAll("");
    }

    /** 字符串里是否含有空白字符。 */
    public static boolean containsWhitespace(String value) {
        return value != null && WHITESPACE.matcher(value).find();
    }

    /**
     * CSV 导入行校验：引号必须成对出现，否则整行结构损坏，必须报错。
     *
     * 【注意】这里不再因为行内含普通空格 / 换行而拒绝——
     * 那些空白会在后续按字段清洗掉；但**引号不配对**是真正的格式错误，
     * 必须让用户知道，否则整行数据会被错误地拼接。
     */
    public static void requireCsvRecord(String line) {
        boolean quoted = false;
        boolean fieldStart = true;
        for (int index = 0; index < line.length(); index++) {
            char character = line.charAt(index);
            if (character == '"' && (quoted || fieldStart)) {
                if (quoted && index + 1 < line.length() && line.charAt(index + 1) == '"') index++;
                else quoted = !quoted;
            }
            fieldStart = !quoted && character == ',';
        }
        if (quoted) throw new IllegalArgumentException("CSV 引号未闭合，请检查文件格式！");
    }

    static boolean applies(String method, String path) {
        return WRITE_METHODS.contains(method) && !path.equals("/mcp") && !path.startsWith("/mcp/");
    }
}
