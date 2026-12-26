package com.hospital.spd.supplychain;

import com.hospital.spd.common.ApiResponse;
import com.hospital.spd.common.PageResponse;
import com.hospital.spd.supplychain.service.InventoryService;
import com.hospital.spd.supplychain.service.BatchPriceAdjustmentService;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

/**
 * Exposes inventory balance, batch, stocktaking, and batch price adjustment endpoints.
 */
@RestController
@RequestMapping("/inventory")
public class InventoryController {

    private final InventoryService service;
    private final BatchPriceAdjustmentService priceAdjustments;

    public InventoryController(InventoryService service, BatchPriceAdjustmentService priceAdjustments) {
        this.service = service;
        this.priceAdjustments = priceAdjustments;
    }

    @GetMapping("/loose-stock")
    public ApiResponse<PageResponse<Map<String, Object>>> looseStock(@RequestParam Map<String, String> params) {
        return ApiResponse.ok(service.looseStock(params));
    }

    @GetMapping("/balances")
    public ApiResponse<Map<String, Object>> balances(@RequestParam Map<String, String> params) {
        return ApiResponse.ok(service.balances(params));
    }

    @GetMapping("/quota-package-stock")
    public ApiResponse<Map<String, Object>> quotaPackageStock(@RequestParam Map<String, String> params) {
        return ApiResponse.ok(service.quotaPackageStock(params));
    }

    @GetMapping("/unique-code-stock")
    public ApiResponse<Map<String, Object>> uniqueCodeStock(@RequestParam Map<String, String> params) {
        return ApiResponse.ok(service.uniqueCodeStock(params));
    }

    @GetMapping("/batches")
    public ApiResponse<Map<String, Object>> batches(@RequestParam Map<String, String> params) {
        return ApiResponse.ok(service.batches(params));
    }

    @PostMapping("/stocktaking")
    public ApiResponse<Map<String, Object>> createStocktaking(@jakarta.validation.Valid @RequestBody StocktakingRequest request) {
        return ApiResponse.ok(service.createStocktaking(request));
    }

    @GetMapping("/stocktaking/options")
    public ApiResponse<Map<String, Object>> stocktakingOptions() {
        return ApiResponse.ok(service.stocktakingOptions());
    }

    @PostMapping("/stocktaking/sheets")
    public ApiResponse<Map<String, Object>> createStocktakingSheet(@jakarta.validation.Valid @RequestBody StocktakingSheetRequest request) {
        return ApiResponse.ok(service.createStocktakingSheet(request));
    }

    @PostMapping("/stocktaking/sheets/preview")
    public ApiResponse<Map<String, Object>> previewStocktakingSheet(@jakarta.validation.Valid @RequestBody StocktakingSheetRequest request) {
        return ApiResponse.ok(service.previewStocktakingSheet(request));
    }

    @GetMapping("/stocktaking/{stocktakingNo}/items")
    public ApiResponse<Map<String, Object>> stocktakingItems(@PathVariable String stocktakingNo) {
        return ApiResponse.ok(service.stocktakingItems(stocktakingNo));
    }

    @PostMapping("/stocktaking/{no}/cancel")
    public ApiResponse<Map<String,Object>> cancelCount(@PathVariable String no,@RequestParam int round) {
        return ApiResponse.ok(service.cancelCount(no,round));
    }

    public record ScanRequest(String code, int round) {}

    public record RevokeScan(int round, String reason) {}

    @PostMapping("/stocktaking/{stocktakingNo}/scans/{scanId}/revoke")
    public ApiResponse<Map<String, Object>> revokeScan(@PathVariable String stocktakingNo,
            @PathVariable long scanId, @RequestBody RevokeScan request) {
        return ApiResponse.ok(service.revokeScan(stocktakingNo, scanId, request.round(), request.reason()));
    }

    @GetMapping("/stocktaking/{stocktakingNo}/missing")
    public ApiResponse<Map<String, Object>> missing(@PathVariable String stocktakingNo) {
        return ApiResponse.ok(service.missingStocktaking(stocktakingNo));
    }

    @PostMapping("/stocktaking/{stocktakingNo}/scan")
    public ApiResponse<Map<String, Object>> scanStocktaking(@PathVariable String stocktakingNo, @RequestBody ScanRequest request) {
        return ApiResponse.ok(service.scanStocktaking(stocktakingNo, request.code(), request.round()));
    }

    @PutMapping("/stocktaking/{stocktakingNo}/items")
    public ApiResponse<Map<String, Object>> updateStocktakingItems(@PathVariable String stocktakingNo,
                                                                   @jakarta.validation.Valid @RequestBody StocktakingItemsUpdateRequest request) {
        return ApiResponse.ok(service.updateStocktakingItems(stocktakingNo, request));
    }

    @PutMapping("/stocktaking/{stocktakingNo}/submit")
    public ApiResponse<Map<String, Object>> submitStocktaking(@PathVariable String stocktakingNo,
            @jakarta.validation.Valid @RequestBody StocktakingItemsUpdateRequest request) {
        return ApiResponse.ok(service.submitStocktaking(stocktakingNo, request));
    }

    @PutMapping("/stocktaking/{stocktakingNo}/reject")
    public ApiResponse<Map<String, Object>> rejectStocktaking(@PathVariable String stocktakingNo,
            @RequestParam int round, @RequestBody Map<String, String> request) {
        return ApiResponse.ok(service.rejectStocktaking(stocktakingNo, round, request.get("reason")));
    }

    @PutMapping("/stocktaking/{stocktakingNo}/approve")
    public ApiResponse<Map<String, Object>> approveStocktaking(@PathVariable String stocktakingNo, @RequestParam int round) {
        return ApiResponse.ok(service.approveStocktaking(stocktakingNo, round));
    }

    @PostMapping("/batch-price-adjustments/preview")
    public ApiResponse<?> previewPrices(@RequestBody java.util.List<BatchPriceAdjustmentService.ImportLine> lines) {
        return ApiResponse.ok(priceAdjustments.preview(lines));
    }

    @PostMapping("/batch-price-adjustments/import")
    public ApiResponse<?> importPrices(@RequestBody java.util.List<BatchPriceAdjustmentService.ImportLine> lines) {
        return ApiResponse.ok(priceAdjustments.importDrafts(lines));
    }

    @PostMapping("/batch-price-adjustments")
    public ApiResponse<Map<String, Object>> createPriceAdjustment(@jakarta.validation.Valid @RequestBody BatchPriceAdjustmentRequest request) {
        return ApiResponse.ok(priceAdjustments.create(request));
    }

    @PutMapping("/batch-price-adjustments/{adjustmentNo}/approve")
    public ApiResponse<Map<String, Object>> approvePriceAdjustment(@PathVariable String adjustmentNo) {
        return ApiResponse.ok(priceAdjustments.approve(adjustmentNo));
    }

    @GetMapping("/stocktaking")
    public ApiResponse<Map<String, Object>> stocktakingList(@RequestParam Map<String, String> params) {
        return ApiResponse.ok(service.stocktakingList(params));
    }

    @GetMapping("/batch-price-adjustments")
    public ApiResponse<Map<String, Object>> priceAdjustmentList(@RequestParam Map<String, String> params) {
        return ApiResponse.ok(priceAdjustments.list(params));
    }

}
