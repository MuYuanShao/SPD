package com.hospital.spd.masterdata;

public record ApprovalTimelineNode(
        String title,
        String operator,
        String time,
        String status,
        String opinion
) {
    public ApprovalTimelineNode(String title, String operator, String time, String status) {
        this(title, operator, time, status, null);
    }
}
