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
    public ResponseEntity<Map<String, Object>> getStatus(
            @RequestParam(value = "companyId", required = false) Long companyId
    ) {
        return ResponseEntity.ok(bakeryNetworkService.getNetworkStatus(companyId));
    }

    @PostMapping("/directive")
    @ApiMessage("Đã xếp hàng lệnh chỉ đạo gửi xuống loa UDP xưởng bánh")
    public ResponseEntity<Map<String, Object>> sendDirective(@RequestBody Map<String, Object> body) {
        String msg = body != null && body.get("message") != null ? body.get("message").toString() : null;
        Long companyId = null;
        if (body != null && body.get("companyId") != null && !body.get("companyId").toString().isBlank()) {
            companyId = Long.parseLong(body.get("companyId").toString());
        }
        return ResponseEntity.ok(bakeryNetworkService.queueAdminDirective(msg, companyId));
    }
}
