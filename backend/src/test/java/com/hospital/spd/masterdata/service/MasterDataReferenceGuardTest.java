package com.hospital.spd.masterdata.service;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class MasterDataReferenceGuardTest {
    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final MasterDataReferenceGuard guard = new MasterDataReferenceGuard(jdbc);

    @Test
    void warehouseDeletionBlocksOnlyOpenBusinessStates() {
        when(jdbc.queryForList(any(String.class), any(Object[].class))).thenReturn(List.of());

        guard.requireWarehousesDeletable(List.of("WH001"));

        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(jdbc).queryForList(sql.capture(), any(Object[].class));
        assertThat(sql.getValue())
                .contains("receiving_status = 'draft'")
                .contains("status IN ('pending_confirm','need_recalculate')")
                .contains("status IN ('pending_print','available','delivered','signed')")
                .doesNotContain("completed");
    }

    @Test
    void campusDeletionChecksDepartmentAndWarehouseReferences() {
        when(jdbc.queryForList(any(String.class), any(Object[].class))).thenReturn(List.of());

        guard.requireCampusesDeletable(List.of("XQ001"));

        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(jdbc).queryForList(sql.capture(), any(Object[].class));
        assertThat(sql.getValue())
                .contains("FROM sys_dept")
                .contains("FROM warehouse")
                .contains("campus_name=c.campus_name");
    }
}
