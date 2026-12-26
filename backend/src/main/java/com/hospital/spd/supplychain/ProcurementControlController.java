package com.hospital.spd.supplychain;

import com.hospital.spd.common.ApiResponse;
import com.hospital.spd.supplychain.service.ProcurementControlService;
import org.springframework.web.bind.annotation.*;
import com.hospital.spd.supplychain.service.SlotMoveService;

@RestController
public class ProcurementControlController {
    private final ProcurementControlService service;
    private final SlotMoveService slots;
    public ProcurementControlController(ProcurementControlService service, SlotMoveService slots) {
        this.service=service;
        this.slots=slots;
    }

    @GetMapping("/receiving-orders/putaway/recommend")
    public ApiResponse<?> recommend(@RequestParam long warehouse,@RequestParam long batch,@RequestParam int quantity) {
        return ApiResponse.ok(slots.recommend(warehouse,batch,quantity));
    }

    @PostMapping("/receiving-orders/putaway/move")
    public ApiResponse<?> move(@RequestBody SlotMoveService.Move request) {
        return ApiResponse.ok(slots.move(request));
    }
    @GetMapping("/purchase-orders/control")
    public ApiResponse<?> controls(){return ApiResponse.ok(service.list(false));}
    @GetMapping("/receiving-orders/putaway")
    public ApiResponse<?> shelves(){return ApiResponse.ok(service.list(true));}
    @PostMapping("/purchase-orders/control/{action}")
    public ApiResponse<?> change(@PathVariable String action,@RequestBody ProcurementControlService.Command request){
        return ApiResponse.ok(service.change(false,action,request));
    }
    @PostMapping("/receiving-orders/putaway/{action}")
    public ApiResponse<?> shelf(@PathVariable String action,@RequestBody ProcurementControlService.Command request){
        return ApiResponse.ok(service.change(true,action,request));
    }
}
