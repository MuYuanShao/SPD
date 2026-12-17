package com.hospital.spd.supplychain.service;

import com.hospital.spd.supplychain.SupplyChainSupport;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.Map;

/**
 * PDA 离线重放尚未实现。保留 bean 与入口用于返回明确业务提示，禁止伪造成功记录。
 */
@Service
public class OperationalPdaModule {

    public OperationalPdaModule(JdbcTemplate jdbcTemplate, SupplyChainSupport support) {
    }

    public Map<String, Object> uploadPda(Map<String, Object> body) {
        throw new IllegalArgumentException("PDA 离线补传暂未开放：当前版本不会重放离线请求，请在网络可用时直接办理业务");
    }
}
