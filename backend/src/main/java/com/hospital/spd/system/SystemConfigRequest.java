package com.hospital.spd.system;

public record SystemConfigRequest(
        String configType,
        String scopeType,
        String scopeId,
        String configKey,
        String configValue,
        String effectiveMode,
        String expireTime,
        String riskLevel,
        Integer status,
        String scheduledAt
) {
    public SystemConfigRequest(String configType,String scopeType,String scopeId,String configKey,String configValue,
                               String effectiveMode,String expireTime,String riskLevel,Integer status) {
        this(configType,scopeType,scopeId,configKey,configValue,effectiveMode,expireTime,riskLevel,status,null);
    }
}
