package com.hospital.spd.supplychain.service;

import com.hospital.spd.supplychain.SupplyChainSupport;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.verifyNoInteractions;

@ExtendWith(MockitoExtension.class)
class OperationalPdaModuleTest {

    @Mock
    private JdbcTemplate jdbcTemplate;
    @Mock
    private SupplyChainSupport support;

    private OperationalPdaModule module;

    @BeforeEach
    void setUp() {
        module = new OperationalPdaModule(jdbcTemplate, support);
    }

    @Test
    void rejectsOfflineUploadWithoutWritingOrGeneratingDocumentNumber() {
        assertThatThrownBy(() -> module.uploadPda(Map.of(
                "deviceNo", "PDA-009",
                "operationType", "inventory_count"
        ))).isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("离线补传暂未开放");
        verifyNoInteractions(jdbcTemplate, support);
    }

    @Test
    void rejectsOfflineUploadWhenBodyIsEmpty() {
        assertThatThrownBy(() -> module.uploadPda(Map.of())).isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("离线补传暂未开放");
        verifyNoInteractions(jdbcTemplate, support);
    }
}
