package vn.hoidanit.jobhunter.service;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import vn.hoidanit.jobhunter.domain.BakeryStationLog;
import vn.hoidanit.jobhunter.domain.SharedRecipeIndex;
import vn.hoidanit.jobhunter.domain.User;
import vn.hoidanit.jobhunter.repository.BakeryStationLogRepository;
import vn.hoidanit.jobhunter.repository.SharedRecipeIndexRepository;

import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Dịch vụ quản lý kết nối 2 chiều giữa Backend Cloud (Render) và Mạng P2P Xưởng Bánh (JobCake Tracker):
 * 1. Nhận đồng bộ danh bạ máy trạm & chỉ mục tệp từ Tracker qua HTTP POST.
 * 2. Lưu chỉ mục tệp và nhật ký hoạt động vào PostgreSQL (Supabase).
 * 3. Đẩy tín hiệu thời gian thực qua WebSocket STOMP (/topic/bakery-mesh) lên Web Admin (Vercel).
 * 4. Nhận lệnh chỉ đạo của Chủ tiệm từ Web Admin để gửi xuống Tracker phát loa UDP toàn xưởng!
 */
@Service
public class BakeryNetworkService {

    public record StationDto(
            String stationId,
            String bakerName,
            String email,
            String kitchenZone,
            String companyName,
            String ipAddress,
            int tcpPort,
            int udpPort,
            String status,
            long pingMs
    ) {}

    public record RecipeDto(
            String fileName,
            long fileSize,
            String sha256Hash,
            String ownerStationId,
            String ownerName
    ) {}

    public record TrackerSyncRequest(
            String trackerHost,
            int rmiPort,
            String eventType,
            String eventDetail,
            List<StationDto> stations,
            List<RecipeDto> recipes
    ) {}

    private final SharedRecipeIndexRepository recipeRepo;
    private final BakeryStationLogRepository logRepo;
    private final SimpMessagingTemplate messagingTemplate;
    private final AccessService accessService;

    @Value("${app.bakery.tracker-key:jobcake-sweetybynhi-tracker-2026}")
    private String expectedTrackerKey;

    private volatile String lastTrackerHost = "";
    private volatile int lastRmiPort = 1099;
    private volatile Instant lastSyncTime = null;
    private final CopyOnWriteArrayList<StationDto> liveStations = new CopyOnWriteArrayList<>();
    private final ConcurrentLinkedQueue<String> pendingDirectives = new ConcurrentLinkedQueue<>();

    public BakeryNetworkService(SharedRecipeIndexRepository recipeRepo,
                                BakeryStationLogRepository logRepo,
                                SimpMessagingTemplate messagingTemplate,
                                AccessService accessService) {
        this.recipeRepo = recipeRepo;
        this.logRepo = logRepo;
        this.messagingTemplate = messagingTemplate;
        this.accessService = accessService;
    }

    @Transactional
    public Map<String, Object> handleTrackerSync(String trackerKeyHeader, TrackerSyncRequest req) {
        if (expectedTrackerKey != null && !expectedTrackerKey.isBlank()
                && !expectedTrackerKey.equals(trackerKeyHeader)) {
            throw new AccessDeniedException("Invalid X-Tracker-Key");
        }

        this.lastTrackerHost = req.trackerHost() != null ? req.trackerHost() : "";
        this.lastRmiPort = req.rmiPort() > 0 ? req.rmiPort() : 1099;
        String evType = req.eventType() != null ? req.eventType() : "HEARTBEAT_SYNC";
        if ("TRACKER_STOP".equalsIgnoreCase(evType)) {
            this.lastSyncTime = null;
        } else {
            this.lastSyncTime = Instant.now();
        }

        List<StationDto> incomingStations = req.stations() != null ? req.stations() : List.of();
        Map<String, StationDto> stationMap = new HashMap<>();
        for (StationDto st : incomingStations) {
            if (st.stationId() != null) stationMap.put(st.stationId(), st);
        }
        liveStations.clear();
        liveStations.addAll(incomingStations);

        // Cập nhật bảng chỉ mục tệp công thức trên PostgreSQL
        List<RecipeDto> incomingRecipes = req.recipes() != null ? req.recipes() : List.of();
        recipeRepo.deleteAllInBatch();
        List<SharedRecipeIndex> entities = new ArrayList<>();
        for (RecipeDto r : incomingRecipes) {
            SharedRecipeIndex idx = new SharedRecipeIndex();
            idx.setFileName(r.fileName());
            idx.setFileSize(r.fileSize());
            idx.setSha256Hash(r.sha256Hash());
            idx.setStationId(r.ownerStationId());
            idx.setBakerName(r.ownerName());
            StationDto ownerSt = stationMap.get(r.ownerStationId());
            idx.setKitchenZone(ownerSt != null ? ownerSt.kitchenZone() : "Xưởng Bánh");
            idx.setCompanyName(ownerSt != null ? ownerSt.companyName() : "Sweetybynhi");
            entities.add(idx);
        }
        if (!entities.isEmpty()) {
            recipeRepo.saveAll(entities);
        }

        // Chỉ lưu các sự kiện ý nghĩa vào bảng nhật ký PostgreSQL (bỏ qua HEARTBEAT_SYNC lặp lại mỗi 4s)
        if (!"HEARTBEAT_SYNC".equalsIgnoreCase(evType)) {
            BakeryStationLog log = new BakeryStationLog();
            log.setTrackerHost(this.lastTrackerHost + ":" + this.lastRmiPort);
            log.setEventType(evType);
            log.setDetail(req.eventDetail());
            log.setActiveStationCount(incomingStations.size());
            log.setSharedRecipeCount(incomingRecipes.size());
            logRepo.save(log);
        }

        // Lấy toàn bộ lệnh chỉ đạo đang chờ từ Chủ tiệm gửi xuống xưởng
        List<String> directivesToDeliver = new ArrayList<>();
        String cmd;
        while ((cmd = pendingDirectives.poll()) != null) {
            directivesToDeliver.add(cmd);
        }

        messagingTemplate.convertAndSend("/topic/bakery-mesh", "REFRESH");

        Map<String, Object> result = new HashMap<>();
        result.put("syncedAt", this.lastSyncTime != null ? this.lastSyncTime.toString() : Instant.now().toString());
        result.put("pendingDirectives", directivesToDeliver);
        return result;
    }

    @Transactional(readOnly = true)
    public Map<String, Object> getNetworkStatus() {
        requireStaffOrAdmin();
        boolean trackerOnline = lastSyncTime != null
                && Duration.between(lastSyncTime, Instant.now()).getSeconds() <= 15;

        Map<String, Object> res = new HashMap<>();
        res.put("trackerOnline", trackerOnline);
        res.put("trackerHost", lastTrackerHost);
        res.put("rmiPort", lastRmiPort);
        res.put("lastSyncAt", lastSyncTime != null ? lastSyncTime.toString() : null);
        res.put("onlineStations", trackerOnline ? List.copyOf(liveStations) : List.of());
        res.put("sharedRecipes", recipeRepo.findTop100ByOrderByUpdatedAtDesc());
        res.put("recentLogs", logRepo.findTop50ByOrderByCreatedAtDesc());
        res.put("pendingDirectiveCount", pendingDirectives.size());
        return res;
    }

    @Transactional
    public Map<String, Object> queueAdminDirective(String message) {
        User admin = requireStaffOrAdmin();
        if (message == null || message.isBlank()) {
            throw new IllegalArgumentException("Nội dung thông báo không được để trống");
        }
        String formatted = message.trim() + " — (" + admin.getName() + ")";
        pendingDirectives.offer(formatted);

        BakeryStationLog log = new BakeryStationLog();
        log.setTrackerHost("WEB_ADMIN");
        log.setEventType("ADMIN_DIRECTIVE");
        log.setDetail("Chủ tiệm/Quản lý " + admin.getName() + " phát thông báo xuống xưởng: \"" + message.trim() + "\"");
        log.setActiveStationCount(liveStations.size());
        log.setSharedRecipeCount((int) recipeRepo.count());
        logRepo.save(log);

        messagingTemplate.convertAndSend("/topic/bakery-mesh", "REFRESH");

        return Map.of(
                "queued", true,
                "directive", formatted,
                "pendingCount", pendingDirectives.size()
        );
    }

    private User requireStaffOrAdmin() {
        User user = accessService.currentUser();
        boolean hasAdminAccess = accessService.isAdmin(user)
                || (user.getRole() != null && user.getRole().getPermissions() != null
                    && !user.getRole().getPermissions().isEmpty());
        if (!hasAdminAccess) {
            throw new AccessDeniedException("Chỉ Quản trị viên / Quản lý tiệm bánh mới được truy cập Mạng xưởng bánh");
        }
        return user;
    }
}
