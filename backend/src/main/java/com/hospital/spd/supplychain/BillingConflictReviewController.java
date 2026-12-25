package com.hospital.spd.supplychain;

import com.hospital.spd.common.ApiResponse;
import com.hospital.spd.supplychain.service.BillingConflictReviewService;
import org.springframework.web.bind.annotation.*;

@RestController
public class BillingConflictReviewController {
    private final BillingConflictReviewService service;
    public BillingConflictReviewController(BillingConflictReviewService service) { this.service=service; }
    public record Review(long version,String reason) {}

    @PutMapping("/operational-closure/settlements/items/{item}/review-conflict")
    public ApiResponse<Boolean> review(@PathVariable long item,@RequestBody Review review) {
        service.review(item,review.version(),review.reason());
        return ApiResponse.ok(true);
    }
}
