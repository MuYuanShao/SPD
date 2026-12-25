package com.hospital.spd.supplychain;

import com.hospital.spd.common.PageRequest;
import com.hospital.spd.supplychain.service.OperationalDeliveryModule.SignConflict;
import com.hospital.spd.common.PageResponse;
import com.hospital.spd.common.ApiResponse;
import com.hospital.spd.supplychain.service.OperationalClosureService;
import com.hospital.spd.supplychain.service.ManualSettlementGenerationRequest;
import jakarta.validation.Valid;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.web.bind.annotation.*;

import java.util.Map;
import java.util.List;

import static com.hospital.spd.supplychain.OperationalCommandRequests.*;
import static com.hospital.spd.supplychain.DepartmentRequisitionSmartRequests.*;

/**
 * Exposes the operational closure endpoints for shortage, requisition, delivery, consumption, and settlement flows.
 */
@RestController
@RequestMapping("/operational-closure")
public class OperationalClosureController {

    private final OperationalClosureService service;

    public OperationalClosureController(OperationalClosureService service) {
        this.service = service;
    }

    @GetMapping("/overview")
    public ApiResponse<Map<String, Object>> overview() {
        return ApiResponse.ok(service.overview());
    }

    @GetMapping("/options")
    public ApiResponse<Map<String, Object>> options() {
        return ApiResponse.ok(service.options());
    }

    @GetMapping("/lists/{type}")
    public ApiResponse<Map<String, Object>> list(@PathVariable String type,
                                                 @RequestParam Map<String, String> params) {
        return ApiResponse.ok(service.list(type, params));
    }

    @GetMapping("/red-flush/options")
    public ApiResponse<Map<String, Object>> redFlushOptions() {
        return ApiResponse.ok(service.redFlushOptions());
    }

    @GetMapping("/red-flush/{flushNo}")
    public ApiResponse<Map<String, Object>> redFlushDetail(@PathVariable String flushNo) {
        return ApiResponse.ok(service.redFlushDetail(flushNo));
    }

    @GetMapping("/requisitions/{requisitionNo}/items")
    public ApiResponse<Map<String, Object>> requisitionDetails(@PathVariable String requisitionNo) {
        return ApiResponse.ok(service.requisitionDetails(requisitionNo));
    }

    @GetMapping("/requisitions/options")
    public ApiResponse<Map<String, Object>> requisitionOptions() {
        return ApiResponse.ok(service.requisitionOptions());
    }

    @GetMapping("/requisitions/departments/{deptCode}/warehouses")
    public ApiResponse<List<Map<String, Object>>> requisitionWarehouses(@PathVariable String deptCode) {
        return ApiResponse.ok(service.requisitionWarehouses(deptCode));
    }

    @GetMapping("/picking/requisitions")
    public ApiResponse<Map<String, Object>> pickingRequisitions(@RequestParam Map<String, String> params) {
        return ApiResponse.ok(service.pickingRequisitions(params));
    }

    @GetMapping("/picking/package-labels")
    public ApiResponse<Map<String, Object>> availablePackageLabels(@RequestParam Map<String, String> params) {
        return ApiResponse.ok(service.availablePackageLabels(params));
    }

    @GetMapping("/picking/package-labels/{labelNo}")
    public ApiResponse<Map<String, Object>> packageLabelDetail(@PathVariable String labelNo) {
        return ApiResponse.ok(service.packageLabelDetail(labelNo));
    }

    @GetMapping("/picking/unique-codes")
    public ApiResponse<Map<String, Object>> availableUniqueCodes(@RequestParam Map<String, String> params) {
        return ApiResponse.ok(service.availableUniqueCodes(params));
    }

    @GetMapping("/picking/loose-stock")
    public ApiResponse<Map<String, Object>> availableLooseStock(@RequestParam Map<String, String> params) {
        return ApiResponse.ok(service.availableLooseStock(params));
    }

    @PostMapping("/picking/confirm-loose")
    public ApiResponse<Map<String, Object>> confirmLoosePicking(@Valid @RequestBody LoosePickingRequest request) {
        return ApiResponse.ok(service.confirmLoosePicking(request));
    }

    @PostMapping("/picking/confirm-high-value")
    public ApiResponse<Map<String, Object>> confirmHighValuePicking(
            @Valid @RequestBody HighValuePickingRequest request) {
        return ApiResponse.ok(service.confirmHighValuePicking(request));
    }

    @PostMapping("/shortage/generate")
    public ApiResponse<Map<String, Object>> generateShortage(@Valid @RequestBody ShortageRequest request) {
        return ApiResponse.ok(service.generateShortage(request));
    }

    @PostMapping("/shortage/smart-analysis")
    public ApiResponse<Map<String, Object>> smartReplenishmentAnalysis(@Valid @RequestBody SmartAnalysisRequest request) {
        return ApiResponse.ok(service.smartReplenishmentAnalysis(request));
    }

    @PostMapping("/requisitions")
    public ApiResponse<Map<String, Object>> createRequisition(
            @Valid @RequestBody CreateRequisitionRequest request,
            HttpServletResponse response) {
        if (request.destinationWarehouseId() == null && request.destinationWarehouseName() != null) {
            response.setHeader("Deprecation", "true");
            response.setHeader("Link", "</api/operational-closure/requisitions>; rel=successor-version");
        }
        return ApiResponse.ok(service.createRequisition(request));
    }

    @PostMapping("/requisitions/smart-analysis")
    public ApiResponse<Map<String, Object>> analyzeDepartmentRequisition(
            @Valid @RequestBody AnalysisRequest request) {
        return ApiResponse.ok(service.analyzeDepartmentRequisition(request));
    }

    @PostMapping("/requisitions/from-smart-analysis")
    public ApiResponse<Map<String, Object>> generateDepartmentRequisitions(
            @Valid @RequestBody GenerateRequest request) {
        return ApiResponse.ok(service.generateDepartmentRequisitions(request));
    }

    @PutMapping("/requisitions/{requisitionNo}/action")
    public ApiResponse<Map<String, Object>> processRequisition(@PathVariable String requisitionNo,
                                                                @Valid @RequestBody RequisitionActionRequest request) {
        return ApiResponse.ok(service.processRequisition(requisitionNo, request));
    }

    @PostMapping("/deliveries")
    public ApiResponse<Map<String, Object>> createDelivery(@Valid @RequestBody DeliveryRequest request) {
        return ApiResponse.ok(service.createDelivery(request));
    }

    @PostMapping("/picking/confirm")
    public ApiResponse<Map<String, Object>> confirmPicking(@Valid @RequestBody PackagePickingRequest request) {
        return ApiResponse.ok(service.confirmPicking(request));
    }

    public record ReturnCheck(String code, java.math.BigDecimal quantity) {}

    @PutMapping("/deliveries/{deliveryNo}/verify-return")
    public ApiResponse<Map<String, Object>> verifyReturn(@PathVariable String deliveryNo, @RequestBody ReturnCheck check) {
        return ApiResponse.ok(service.verifyReturn(deliveryNo, check.code(), check.quantity()));
    }

    @PutMapping("/deliveries/{deliveryNo}/sign")
    public ApiResponse<Map<String, Object>> signDelivery(@PathVariable String deliveryNo,
                                                         @RequestBody(required = false) Map<String, Object> body) {
        return ApiResponse.ok(service.signDelivery(deliveryNo, body));
    }

    @ExceptionHandler(SignConflict.class)
    @ResponseStatus(org.springframework.http.HttpStatus.CONFLICT)
    public ApiResponse<Map<String, Object>> signConflict(SignConflict conflict) {
        return new ApiResponse<>(409, conflict.getMessage(), conflict.receipt, java.time.OffsetDateTime.now());
    }

    @GetMapping("/consumptions/options")
    public ApiResponse<List<Map<String, Object>>> consumptionOptions() {
        return ApiResponse.ok(service.consumptionOptions());
    }

    @PostMapping("/consumptions")
    public ApiResponse<Map<String, Object>> createConsumption(@Valid @RequestBody ConsumptionRequest request) {
        return ApiResponse.ok(service.createConsumption(request));
    }

    @GetMapping("/consumptions/resolve")
    public ApiResponse<Map<String, Object>> resolveConsumptionProduct(
            @RequestParam(defaultValue = "") String queryCode) {
        return ApiResponse.ok(service.resolveConsumptionProduct(queryCode));
    }

    public record LooseReturn(long itemId, java.math.BigDecimal quantity, String requestKey) {}

    @PutMapping("/consumptions/{consumptionNo}/reverse-tertiary-loose")
    public ApiResponse<Map<String,Object>> returnLoose(@PathVariable String consumptionNo, @RequestBody LooseReturn request) {
        return ApiResponse.ok(service.returnLoose(consumptionNo,request.itemId(),request.quantity(),request.requestKey()));
    }

    @PutMapping("/consumptions/{consumptionNo}/reverse")
    public ApiResponse<Map<String, Object>> reverseConsumption(@PathVariable String consumptionNo) {
        return ApiResponse.ok(service.reverseConsumption(consumptionNo));
    }

    @PostMapping("/settlements/generate")
    public ApiResponse<Map<String, Object>> generateMissingSettlements(
            @Valid @RequestBody ManualSettlementGenerationRequest request) {
        return ApiResponse.ok(service.generateMissingSettlements(request));
    }
    @PutMapping("/settlements/{settlementNo}/confirm")
    public ApiResponse<Map<String, Object>> confirmSettlement(@PathVariable String settlementNo) {
        return ApiResponse.ok(service.confirmSettlement(settlementNo));
    }

    @PostMapping("/pda/offline-upload")
    public ApiResponse<Map<String, Object>> uploadPda(@Valid @RequestBody PdaUploadRequest request) {
        return ApiResponse.ok(service.uploadPda(request));
    }

    @GetMapping("/cold-chain/options")
    public ApiResponse<Map<String, Object>> coldChainOptions(
            @RequestParam(defaultValue = "") String warehouseKeyword,
            @RequestParam(defaultValue = "") String productKeyword) {
        return ApiResponse.ok(service.coldChainOptions(warehouseKeyword, productKeyword));
    }

    @PostMapping("/cold-chain/exceptions")
    public ApiResponse<Map<String, Object>> coldChainException(@Valid @RequestBody ColdChainExceptionRequest request) {
        return ApiResponse.ok(service.coldChainException(request));
    }

    @PutMapping("/recalls/{no}/release/{action}")
    public ApiResponse<Map<String,Object>> releaseFreeze(@PathVariable String no,@PathVariable String action) {
        return ApiResponse.ok(service.releaseFreeze(no,action));
    }

    @PostMapping("/recalls")
    public ApiResponse<Map<String, Object>> createRecall(@Valid @RequestBody RecallRequest request) {
        return ApiResponse.ok(service.createRecall(request));
    }

    @GetMapping("/picking/recall-receipts")
    public ApiResponse<List<Map<String, Object>>> pendingRecallReceipts() {
        return ApiResponse.ok(service.pendingRecallReceipts());
    }

    @GetMapping("/picking/recall-receipts/page")
    public ApiResponse<PageResponse<Map<String, Object>>> pendingRecallReceiptsPage(@RequestParam Map<String, String> params) {
        return ApiResponse.ok(service.pendingRecallReceipts(PageRequest.from(params)));
    }

    @PutMapping("/picking/recall-receipts/{recallNo}")
    public ApiResponse<Map<String, Object>> receiveRecall(@PathVariable String recallNo) {
        return ApiResponse.ok(service.receiveRecall(recallNo));
    }

    @GetMapping("/recalls/batches")
    public ApiResponse<Map<String, Object>> recallBatches(@RequestParam(defaultValue = "") String productCode,
                                                          @RequestParam(defaultValue = "") String warehouseName) {
        return ApiResponse.ok(service.recallBatches(productCode, warehouseName));
    }

    @GetMapping("/recalls/inventory")
    public ApiResponse<Map<String, Object>> recallInventory(@RequestParam Map<String, String> params) {
        return ApiResponse.ok(service.recallInventory(params));
    }

    @PostMapping("/high-value/charges")
    public ApiResponse<Map<String, Object>> highValueCharge(@Valid @RequestBody HighValueChargeRequest request) {
        return ApiResponse.ok(service.highValueCharge(request));
    }

    @PostMapping("/high-value/patient-bindings")
    public ApiResponse<Map<String, Object>> bindHighValuePatient(@Valid @RequestBody HighValuePatientBindingRequest request) {
        return ApiResponse.ok(service.bindHighValuePatient(request));
    }

    @PostMapping("/high-value/billing-callback")
    public ApiResponse<Map<String, Object>> highValueBillingCallback(@Valid @RequestBody HighValueBillingCallbackRequest request) {
        return ApiResponse.ok(service.receiveHighValueBillingCallback(request));
    }

    @PostMapping("/high-value/low-value-internal")
    public ApiResponse<Map<String,Object>> chargeLoose(@RequestBody Map<String,String> body) {
        return ApiResponse.ok(service.chargeLoose(body.get("consumptionNo"),body.get("patientNo")));
    }

    @PostMapping("/high-value/low-value-refunds/{action}")
    public ApiResponse<Map<String,Object>> lowValueRefund(@PathVariable String action,@RequestBody LowValueRefundRequest request) {
        return ApiResponse.ok(service.lowValueRefund(request,action));
    }

    public record RefundBatch(List<String> chargeNos) {}

    @PostMapping("/high-value/refund-test/batch")
    public ApiResponse<Map<String,Object>> testBatchRefund(@RequestBody RefundBatch request) {
        return ApiResponse.ok(service.testBatchRefund(request.chargeNos()));
    }

    @PostMapping("/high-value/refund-test")
    public ApiResponse<Map<String,Object>> testRefund(@RequestBody Map<String,String> body) {
        return ApiResponse.ok(service.testRefund(body.get("chargeNo")));
    }

    @PostMapping("/high-value/his-refunds")
    public ApiResponse<Map<String,Object>> refund(@RequestBody Map<String,String> body) {
        return ApiResponse.ok(service.refund(body.get("externalChargeNo"),body.get("refundNo")));
    }

}
