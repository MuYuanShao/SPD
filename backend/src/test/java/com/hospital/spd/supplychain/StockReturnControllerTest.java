package com.hospital.spd.supplychain;

import com.hospital.spd.common.PageRequest;
import com.hospital.spd.common.PageResponse;
import com.hospital.spd.supplychain.service.StockReturnService;
import org.junit.jupiter.api.Test;
import java.util.List;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class StockReturnControllerTest {
    private final StockReturnService service = mock(StockReturnService.class);
    private final StockReturnController controller = new StockReturnController(service);
    private final Map<String,Object> result = Map.of("returnNo", "R1");

    @Test
    void distinguishesQueueFromHistoryAndForwardsFilters() {
        var rows = List.of(result);
        when(service.options()).thenReturn(result);
        when(service.candidates(1L, "batch", 2L, "B", "P")).thenReturn(rows);
        when(service.records(false)).thenReturn(rows);
        when(service.records(true)).thenReturn(List.of());
        assertEquals(result, controller.options().data());
        assertEquals(rows, controller.candidates(1L, "batch", 2L, "B", "P").data());
        assertEquals(rows, controller.records().data());
        assertTrue(controller.queue().data().isEmpty());
        verify(service).records(true);
    }

    @Test
    void defaultsToPendingAndAcceptsExplicitStatus() {
        var page = new PageResponse<>(List.of(result), 11, 2, 10, null);
        when(service.pickingQueue(new PageRequest(2, 10, 10), "pending_confirm")).thenReturn(page);
        assertEquals(page, controller.queuePage(Map.of("page","2","size","10")).data());
        controller.queuePage(Map.of("status","all"));
        verify(service).pickingQueue(any(), eq("all"));
    }

    @Test
    void submitsConfirmsAndCancelsByReturnNumber() {
        var request = mock(StockReturnService.ReturnRequest.class);
        when(service.submit(request)).thenReturn(result);
        assertEquals(result, controller.submit(request).data());
        controller.confirmWarehouseReturn("R1");
        controller.cancelWarehouseReturn("R2");
        verify(service).confirmWarehouseReturn("R1");
        verify(service).cancelWarehouseReturn("R2");
    }

    @Test
    void passesFinancePeriodAndReceiptUnchanged() {
        when(service.setPeriod("2026-10", false)).thenReturn(result);
        when(service.approveCredit("R1", "2026-10", "C1")).thenReturn(result);
        assertEquals(result, controller.period("2026-10", new StockReturnController.PeriodChange(false)).data());
        var body = new StockReturnController.CreditRequest("2026-10", "C1");
        assertEquals(result, controller.credit("R1", body).data());
    }
}
