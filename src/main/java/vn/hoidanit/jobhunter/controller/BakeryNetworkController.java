package vn.hoidanit.jobhunter.controller;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import vn.hoidanit.jobhunter.service.BakeryNetworkService;
import vn.hoidanit.jobhunter.util.annotation.ApiMessage;

import java.util.Map;

@RestController
@RequestMapping("/api/v1/bakery-network")
public class BakeryNetworkController {

    private final BakeryNetworkService bakeryNetworkService;

    public BakeryNetworkController(BakeryNetworkService bakeryNetworkService) {
        this.bakeryNetworkService = bakeryNetworkService;
    }

    @PostMapping("/sync")
    @ApiMessage("Đồng bộ trạng thái Tracker xưởng bánh thành công")
    public ResponseEntity<Map<String, Object>> syncFromTracker(
            @RequestHeader(value = "X-Tracker-Key", required = false) String trackerKey,
            @RequestBody BakeryNetworkService.TrackerSyncRequest request
    ) {
        return ResponseEntity.ok(bakeryNetworkService.handleTrackerSync(trackerKey, request));
    }

    @GetMapping("/status")
    @ApiMessage("Lấy trạng thái mạng lưới máy trạm xưởng bánh")
    public ResponseEntity<Map<String, Object>> getStatus() {
        return ResponseEntity.ok(bakeryNetworkService.getNetworkStatus());
    }

    @PostMapping("/directive")
    @ApiMessage("Đã xếp hàng lệnh chỉ đạo gửi xuống loa UDP xưởng bánh")
    public ResponseEntity<Map<String, Object>> sendDirective(@RequestBody Map<String, String> body) {
        return ResponseEntity.ok(bakeryNetworkService.queueAdminDirective(body.get("message")));
    }
}
