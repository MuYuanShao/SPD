package com.hospital.spd.supplychain.service;

import com.hospital.spd.common.PageRequest;
import com.hospital.spd.common.PageResponse;
import com.hospital.spd.supplychain.*;
import com.hospital.spd.supplychain.OperationalCommandRequests.*;
import com.hospital.spd.supplychain.DepartmentRequisitionSmartRequests.*;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletResponse;
import java.util.List;
import java.util.Map;
import static java.math.BigDecimal.ONE;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class OperationalClosureControllerTest {
    private final OperationalClosureService service = mock(OperationalClosureService.class);
    private final OperationalClosureController controller = new OperationalClosureController(service);
    private final Map<String,Object> result = Map.of("no", "N1");

    @Test
    void forwardsQueryFiltersAndReturnsServiceData() {
        var params = Map.of("keyword", "P1");
        when(service.overview()).thenReturn(Map.of("source", "overview"));
        assertEquals(Map.of("source", "overview"), controller.overview().data());
        when(service.options()).thenReturn(Map.of("source", "options"));
        assertEquals(Map.of("source", "options"), controller.options().data());
        when(service.redFlushOptions()).thenReturn(Map.of("source", "redFlushOptions"));
        assertEquals(Map.of("source", "redFlushOptions"), controller.redFlushOptions().data());
        when(service.requisitionOptions()).thenReturn(Map.of("source", "requisitionOptions"));
        assertEquals(Map.of("source", "requisitionOptions"), controller.requisitionOptions().data());
        when(service.list("shortage", params)).thenReturn(Map.of("source", "list"));
        assertEquals(Map.of("source", "list"), controller.list("shortage", params).data());
        when(service.redFlushDetail("N1")).thenReturn(Map.of("source", "redFlushDetail"));
        assertEquals(Map.of("source", "redFlushDetail"), controller.redFlushDetail("N1").data());
        when(service.requisitionDetails("N1")).thenReturn(Map.of("source", "requisitionDetails"));
        assertEquals(Map.of("source", "requisitionDetails"), controller.requisitionDetails("N1").data());
        when(service.pickingRequisitions(params)).thenReturn(Map.of("source", "pickingRequisitions"));
        assertEquals(Map.of("source", "pickingRequisitions"), controller.pickingRequisitions(params).data());
        when(service.availablePackageLabels(params)).thenReturn(Map.of("source", "availablePackageLabels"));
        assertEquals(Map.of("source", "availablePackageLabels"), controller.availablePackageLabels(params).data());
        when(service.packageLabelDetail("N1")).thenReturn(Map.of("source", "packageLabelDetail"));
        assertEquals(Map.of("source", "packageLabelDetail"), controller.packageLabelDetail("N1").data());
        when(service.availableUniqueCodes(params)).thenReturn(Map.of("source", "availableUniqueCodes"));
        assertEquals(Map.of("source", "availableUniqueCodes"), controller.availableUniqueCodes(params).data());
        when(service.availableLooseStock(params)).thenReturn(Map.of("source", "availableLooseStock"));
        assertEquals(Map.of("source", "availableLooseStock"), controller.availableLooseStock(params).data());
        when(service.resolveConsumptionProduct("N1")).thenReturn(Map.of("source", "resolveConsumptionProduct"));
        assertEquals(Map.of("source", "resolveConsumptionProduct"), controller.resolveConsumptionProduct("N1").data());
        when(service.reverseConsumption("N1")).thenReturn(Map.of("source", "reverseConsumption"));
        assertEquals(Map.of("source", "reverseConsumption"), controller.reverseConsumption("N1").data());
        when(service.confirmSettlement("N1")).thenReturn(Map.of("source", "confirmSettlement"));
        assertEquals(Map.of("source", "confirmSettlement"), controller.confirmSettlement("N1").data());
        when(service.receiveRecall("N1")).thenReturn(Map.of("source", "receiveRecall"));
        assertEquals(Map.of("source", "receiveRecall"), controller.receiveRecall("N1").data());
        when(service.recallInventory(params)).thenReturn(Map.of("source", "recallInventory"));
        assertEquals(Map.of("source", "recallInventory"), controller.recallInventory(params).data());
        when(service.recallBatches("A", "B")).thenReturn(Map.of("source", "recallBatches"));
        assertEquals(Map.of("source", "recallBatches"), controller.recallBatches("A", "B").data());
        when(service.coldChainOptions("A", "B")).thenReturn(Map.of("source", "coldChainOptions"));
        assertEquals(Map.of("source", "coldChainOptions"), controller.coldChainOptions("A", "B").data());

    }

    @Test
    void passesThroughListAndPageResults() {
        var rows = List.of(result);
        when(service.requisitionWarehouses("D1")).thenReturn(rows);
        when(service.pendingRecallReceipts()).thenReturn(rows);
        var page = new PageResponse<>(rows, 11, 2, 10, null);
        when(service.pendingRecallReceipts(new PageRequest(2,10,10))).thenReturn(page);
        assertEquals(rows, controller.requisitionWarehouses("D1").data());
        assertEquals(rows, controller.pendingRecallReceipts().data());
        assertEquals(page, controller.pendingRecallReceiptsPage(Map.of("page","2","size","10")).data());
    }

    @Test
    void onlyNameBasedWarehouseSelectionIsDeprecated() {
        var request = mock(CreateRequisitionRequest.class);
        when(request.destinationWarehouseId()).thenReturn(null);
        when(service.createRequisition(request)).thenReturn(result);
        var empty = new MockHttpServletResponse();
        assertEquals(result, controller.createRequisition(request, empty).data());
        assertFalse(empty.containsHeader("Deprecation"));

        when(request.destinationWarehouseName()).thenReturn("库房");
        var legacy = new MockHttpServletResponse();
        controller.createRequisition(request, legacy);
        assertEquals("true", legacy.getHeader("Deprecation"));
        assertEquals("</api/operational-closure/requisitions>; rel=successor-version", legacy.getHeader("Link"));

        when(request.destinationWarehouseId()).thenReturn(2L);
        var current = new MockHttpServletResponse();
        controller.createRequisition(request, current);
        assertFalse(current.containsHeader("Deprecation"));
    }

    @Test
    void forwardsReturnQuantityAndPreservesConflictingReceipt() {
        when(service.verifyReturn("D1", "U1", ONE)).thenReturn(result);
        assertEquals(result, controller.verifyReturn("D1", new OperationalClosureController.ReturnCheck("U1", ONE)).data());
        when(service.signDelivery("D1", null)).thenReturn(Map.of("source", "signDelivery"));
        assertEquals(Map.of("source", "signDelivery"), controller.signDelivery("D1", null).data());
        var conflict = new OperationalDeliveryModule.SignConflict(result);
        var response = controller.signConflict(conflict);
        assertEquals(409, response.code());
        assertEquals(conflict.getMessage(), response.message());
        assertEquals(result, response.data());
    }

    @Test
    void confirmLoosePickingForwardsRequest() {
        var request = mock(LoosePickingRequest.class);
        when(service.confirmLoosePicking(request)).thenReturn(result);
        assertEquals(result, controller.confirmLoosePicking(request).data());
    }

    @Test
    void confirmHighValuePickingForwardsRequest() {
        var request = mock(HighValuePickingRequest.class);
        when(service.confirmHighValuePicking(request)).thenReturn(result);
        assertEquals(result, controller.confirmHighValuePicking(request).data());
    }

    @Test
    void generateShortageForwardsRequest() {
        var request = mock(ShortageRequest.class);
        when(service.generateShortage(request)).thenReturn(result);
        assertEquals(result, controller.generateShortage(request).data());
    }

    @Test
    void smartReplenishmentAnalysisForwardsRequest() {
        var request = mock(SmartAnalysisRequest.class);
        when(service.smartReplenishmentAnalysis(request)).thenReturn(result);
        assertEquals(result, controller.smartReplenishmentAnalysis(request).data());
    }

    @Test
    void analyzeDepartmentRequisitionForwardsRequest() {
        var request = mock(AnalysisRequest.class);
        when(service.analyzeDepartmentRequisition(request)).thenReturn(result);
        assertEquals(result, controller.analyzeDepartmentRequisition(request).data());
    }

    @Test
    void generateDepartmentRequisitionsForwardsRequest() {
        var request = mock(GenerateRequest.class);
        when(service.generateDepartmentRequisitions(request)).thenReturn(result);
        assertEquals(result, controller.generateDepartmentRequisitions(request).data());
    }

    @Test
    void processRequisitionForwardsRequest() {
        var request = mock(RequisitionActionRequest.class);
        when(service.processRequisition("R1", request)).thenReturn(result);
        assertEquals(result, controller.processRequisition("R1", request).data());
    }

    @Test
    void createDeliveryForwardsRequest() {
        var request = mock(DeliveryRequest.class);
        when(service.createDelivery(request)).thenReturn(result);
        assertEquals(result, controller.createDelivery(request).data());
    }

    @Test
    void confirmPickingForwardsRequest() {
        var request = mock(PackagePickingRequest.class);
        when(service.confirmPicking(request)).thenReturn(result);
        assertEquals(result, controller.confirmPicking(request).data());
    }

    @Test
    void createConsumptionForwardsRequest() {
        var request = mock(ConsumptionRequest.class);
        when(service.createConsumption(request)).thenReturn(result);
        assertEquals(result, controller.createConsumption(request).data());
    }

    @Test
    void generateMissingSettlementsForwardsRequest() {
        var request = mock(ManualSettlementGenerationRequest.class);
        when(service.generateMissingSettlements(request)).thenReturn(result);
        assertEquals(result, controller.generateMissingSettlements(request).data());
    }

    @Test
    void uploadPdaForwardsRequest() {
        var request = mock(PdaUploadRequest.class);
        when(service.uploadPda(request)).thenReturn(result);
        assertEquals(result, controller.uploadPda(request).data());
    }

    @Test
    void coldChainExceptionForwardsRequest() {
        var request = mock(ColdChainExceptionRequest.class);
        when(service.coldChainException(request)).thenReturn(result);
        assertEquals(result, controller.coldChainException(request).data());
    }

    @Test
    void createRecallForwardsRequest() {
        var request = mock(RecallRequest.class);
        when(service.createRecall(request)).thenReturn(result);
        assertEquals(result, controller.createRecall(request).data());
    }

    @Test
    void highValueChargeForwardsRequest() {
        var request = mock(HighValueChargeRequest.class);
        when(service.highValueCharge(request)).thenReturn(result);
        assertEquals(result, controller.highValueCharge(request).data());
    }

    @Test
    void bindHighValuePatientForwardsRequest() {
        var request = mock(HighValuePatientBindingRequest.class);
        when(service.bindHighValuePatient(request)).thenReturn(result);
        assertEquals(result, controller.bindHighValuePatient(request).data());
    }

    @Test
    void highValueBillingCallbackForwardsRequest() {
        var request = mock(HighValueBillingCallbackRequest.class);
        when(service.receiveHighValueBillingCallback(request)).thenReturn(result);
        assertEquals(result, controller.highValueBillingCallback(request).data());
    }
}
