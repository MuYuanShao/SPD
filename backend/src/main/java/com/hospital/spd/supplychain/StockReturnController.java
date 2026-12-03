package com.hospital.spd.supplychain;

import com.hospital.spd.common.PageRequest;
import com.hospital.spd.common.PageResponse;
import com.hospital.spd.common.ApiResponse;
import com.hospital.spd.supplychain.service.StockReturnService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/** Binds stock return queries, submissions and warehouse confirmations. */
@RestController
@RequestMapping("/stock-returns")
public class StockReturnController {
    private final StockReturnService returns;

    public StockReturnController(StockReturnService returns) {
        this.returns = returns;
    }

    @GetMapping("/options")
    public ApiResponse<Map<String, Object>> options() {
        return ApiResponse.ok(returns.options());
    }

    /**
     * 可退库存候选行。
     * ---------------------------------------------------------------------
     * 参数与前端筛选条件一一对应：
     *   warehouseId          —— 来源库房（必填）
     *   type                 —— 库存类型：batch / trace / package
     *   kind                 —— 退货类型：department（科室退库）/ supplier（退货给供应商）
     *   supplierId           —— 退货供应商（kind=supplier 时必填）
     *   destinationWarehouseId —— 接收中心库（kind=department 时必填）
     *   batchNo              —— 系统批号 / 生产批号
     *   keyword              —— 商品编码 / 商品名称 / 库存码
     */
    @GetMapping("/candidates")
    public ApiResponse<List<Map<String, Object>>> candidates(@RequestParam long warehouseId, @RequestParam String type,
            @RequestParam(defaultValue = "department") String kind,
            @RequestParam(required = false) Long supplierId,
            @RequestParam(required = false) Long destinationWarehouseId,
            @RequestParam(defaultValue = "") String batchNo,
            @RequestParam(defaultValue = "") String keyword) {
        return ApiResponse.ok(returns.candidates(warehouseId, type, kind, supplierId, destinationWarehouseId, batchNo, keyword));
    }

    @GetMapping
    public ApiResponse<List<Map<String, Object>>> records() {
        return ApiResponse.ok(returns.records(false));
    }

    @GetMapping("/picking-queue")
    public ApiResponse<List<Map<String, Object>>> queue() {
        return ApiResponse.ok(returns.records(true));
    }

    @GetMapping("/picking-queue/page")
    public ApiResponse<PageResponse<Map<String, Object>>> queuePage(@RequestParam Map<String, String> params) {
        return ApiResponse.ok(returns.pickingQueue(PageRequest.from(params)));
    }

    @PostMapping
    public ApiResponse<Map<String, Object>> submit(@RequestBody StockReturnService.ReturnRequest request) {
        return ApiResponse.ok(returns.submit(request));
    }

    @PutMapping("/{no}/warehouse-confirm")
    public ApiResponse<Map<String, Object>> confirmWarehouseReturn(@PathVariable String no) {
        return ApiResponse.ok(returns.confirmWarehouseReturn(no));
    }

    @PutMapping("/{no}/cancel")
    public ApiResponse<Map<String, Object>> cancelWarehouseReturn(@PathVariable String no) {
        return ApiResponse.ok(returns.cancelWarehouseReturn(no));
    }
}
