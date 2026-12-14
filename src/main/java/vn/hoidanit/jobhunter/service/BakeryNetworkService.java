package vn.hoidanit.jobhunter.service;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import vn.hoidanit.jobhunter.domain.BakeryStationLog;
import vn.hoidanit.jobhunter.domain.Company;
import vn.hoidanit.jobhunter.domain.SharedRecipeIndex;
import vn.hoidanit.jobhunter.domain.User;
import vn.hoidanit.jobhunter.repository.BakeryStationLogRepository;
import vn.hoidanit.jobhunter.repository.CompanyRepository;
import vn.hoidanit.jobhunter.repository.SharedRecipeIndexRepository;

import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Dịch vụ quản lý kết nối 2 chiều đa tiệm bánh (Multi-Tenant theo companyId)
 * giữa Backend Cloud (Render) và Mạng P2P Xưởng Bánh (JobCake Tracker):
 * - Mỗi tiệm bánh (companyId) được cô lập hoàn toàn máy trạm, chỉ mục tệp công thức, nhật ký và hàng đợi chỉ đạo!
 * - HR/Quản lý tiệm nào chỉ thấy & phát lệnh cho đúng tiệm bánh của mình.
 * - SUPER_ADMIN có thể xem tổng quan toàn hệ thống hoặc lọc/chỉ đạo theo từng tiệm bánh cụ thể.
 */
@Service
public class BakeryNetworkService {

    private static final Long GLOBAL_DIRECTIVE_BUCKET = 0L;

    public record StationDto(
            String stationId,
            String bakerName,
            String email,
            String kitchenZone,
            Long companyId,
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

    public record TargetedDirective(
            Long companyId,
            String companyName,
            String message
    ) {}

    private static class TrackerClusterState {
        volatile String trackerHost = "";
        volatile int rmiPort = 1099;
        volatile Instant lastSyncTime = null;
        final CopyOnWriteArrayList<StationDto> stations = new CopyOnWriteArrayList<>();
        final Set<Long> knownCompanyIds = ConcurrentHashMap.newKeySet();
    }

    private final SharedRecipeIndexRepository recipeRepo;
    private final BakeryStationLogRepository logRepo;
    private final CompanyRepository companyRepo;
    private final SimpMessagingTemplate messagingTemplate;
    private final AccessService accessService;

    @Value("${app.bakery.tracker-key:jobcake-sweetybynhi-tracker-2026}")
    private String expectedTrackerKey;

    // Phân tách trạng thái theo từng Tracker vật lý (trackerHost:rmiPort)
    private final Map<String, TrackerClusterState> trackerClusters = new ConcurrentHashMap<>();
    // Hàng đợi lệnh chỉ đạo phân tách riêng theo từng companyId (0L = lệnh chung toàn hệ thống từ SUPER_ADMIN)
    private final Map<Long, ConcurrentLinkedQueue<TargetedDirective>> directivesByCompany = new ConcurrentHashMap<>();

    public BakeryNetworkService(SharedRecipeIndexRepository recipeRepo,
                                BakeryStationLogRepository logRepo,
                                CompanyRepository companyRepo,
                                SimpMessagingTemplate messagingTemplate,
                                AccessService accessService) {
        this.recipeRepo = recipeRepo;
        this.logRepo = logRepo;
        this.companyRepo = companyRepo;
        this.messagingTemplate = messagingTemplate;
        this.accessService = accessService;
    }

    @Transactional
    public Map<String, Object> handleTrackerSync(String trackerKeyHeader, TrackerSyncRequest req) {
        if (expectedTrackerKey == null || expectedTrackerKey.isBlank() || trackerKeyHeader == null
                || !java.security.MessageDigest.isEqual(expectedTrackerKey.getBytes(java.nio.charset.StandardCharsets.UTF_8),
                        trackerKeyHeader.getBytes(java.nio.charset.StandardCharsets.UTF_8))) {
            throw new AccessDeniedException("Invalid X-Tracker-Key");
        }

        String host = req.trackerHost() != null ? req.trackerHost().trim() : "unknown-tracker";
        int port = req.rmiPort() > 0 ? req.rmiPort() : 1099;
        String clusterKey = host + ":" + port;
        String evType = req.eventType() != null ? req.eventType() : "HEARTBEAT_SYNC";

        TrackerClusterState cluster = trackerClusters.computeIfAbsent(clusterKey, k -> new TrackerClusterState());
        cluster.trackerHost = host;
        cluster.rmiPort = port;

        List<StationDto> incomingStations = req.stations() != null ? req.stations() : List.of();
        List<RecipeDto> incomingRecipes = req.recipes() != null ? req.recipes() : List.of();

        // Lưu tập companyId trước đó thuộc tracker này để dọn đúng dữ liệu cũ của tiệm đó (không xóa tiệm khác!)
        Set<Long> affectedCompanyIds = new HashSet<>(cluster.knownCompanyIds);
        Set<Long> currentCompanyIds = new HashSet<>();
        boolean hasUnassignedStation = false;

        Map<String, StationDto> stationMap = new HashMap<>();
        for (StationDto st : incomingStations) {
            if (st.stationId() != null) stationMap.put(st.stationId(), st);
            if (st.companyId() != null) {
                currentCompanyIds.add(st.companyId());
                affectedCompanyIds.add(st.companyId());
            } else {
                hasUnassignedStation = true;
            }
        }

        if ("TRACKER_STOP".equalsIgnoreCase(evType)) {
            cluster.lastSyncTime = null;
            cluster.stations.clear();
        } else {
            cluster.lastSyncTime = Instant.now();
            cluster.stations.clear();
            cluster.stations.addAll(incomingStations);
            cluster.knownCompanyIds.addAll(currentCompanyIds);
        }

        // Cập nhật chỉ mục tệp công thức trên PostgreSQL CHỈ trong phạm vi các companyId của tracker này
        for (Long cid : affectedCompanyIds) {
            recipeRepo.deleteByCompanyId(cid);
        }
        if (hasUnassignedStation || (affectedCompanyIds.isEmpty() && !"TRACKER_STOP".equalsIgnoreCase(evType))) {
            recipeRepo.deleteByCompanyIdIsNull();
        }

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
            idx.setCompanyId(ownerSt != null ? ownerSt.companyId() : null);
            idx.setCompanyName(ownerSt != null && ownerSt.companyName() != null ? ownerSt.companyName() : "Xưởng nội bộ");
            entities.add(idx);
        }
        if (!entities.isEmpty()) {
            recipeRepo.saveAll(entities);
        }

        // Lưu nhật ký sự kiện ý nghĩa kèm companyId để HR từng tiệm xem đúng lịch sử tiệm mình
        if (!"HEARTBEAT_SYNC".equalsIgnoreCase(evType)) {
            Long logCompanyId = currentCompanyIds.size() == 1 ? currentCompanyIds.iterator().next()
                    : (affectedCompanyIds.size() == 1 ? affectedCompanyIds.iterator().next() : null);
            String logCompanyName = resolveCompanyName(logCompanyId, incomingStations);

            BakeryStationLog log = new BakeryStationLog();
            log.setTrackerHost(clusterKey);
            log.setCompanyId(logCompanyId);
            log.setCompanyName(logCompanyName);
            log.setEventType(evType);
            log.setDetail(req.eventDetail());
            log.setActiveStationCount(incomingStations.size());
            log.setSharedRecipeCount(incomingRecipes.size());
            logRepo.save(log);
        }

        // Chỉ kéo về các lệnh chỉ đạo thuộc đúng các tiệm bánh đang có máy trên Tracker này (+ lệnh chung 0L)
        List<TargetedDirective> deliveredTargeted = new ArrayList<>();
        List<String> deliveredFlat = new ArrayList<>();

        if (!"TRACKER_STOP".equalsIgnoreCase(evType)) {
            Set<Long> bucketsToPoll = new LinkedHashSet<>();
            bucketsToPoll.add(GLOBAL_DIRECTIVE_BUCKET);
            bucketsToPoll.addAll(currentCompanyIds);
            // Nếu tracker mới bật chưa có máy nào hoặc máy offline (companyId == null), cũng kiểm tra knownCompanyIds của tracker này
            bucketsToPoll.addAll(cluster.knownCompanyIds);

            for (Long bucket : bucketsToPoll) {
                ConcurrentLinkedQueue<TargetedDirective> queue = directivesByCompany.get(bucket);
                if (queue == null) continue;
                TargetedDirective item;
                while ((item = queue.poll()) != null) {
                    deliveredTargeted.add(item);
                    deliveredFlat.add(item.message());
                }
            }
        }

        messagingTemplate.convertAndSend("/topic/bakery-mesh", "REFRESH");

        Map<String, Object> result = new HashMap<>();
        result.put("syncedAt", cluster.lastSyncTime != null ? cluster.lastSyncTime.toString() : Instant.now().toString());
        result.put("pendingDirectives", deliveredFlat);
        result.put("targetedDirectives", deliveredTargeted);
        return result;
    }

    @Transactional(readOnly = true)
    public Map<String, Object> getNetworkStatus(Long requestedCompanyId) {
        User currentUser = requireStaffOrAdmin();
        boolean isSuperAdmin = accessService.isAdmin(currentUser);

        // HR/Quản lý tiệm bánh LUÔN bị khóa phạm vi theo đúng công ty của mình; SUPER_ADMIN có thể xem tất cả hoặc lọc theo companyId
        Long effectiveCompanyId = isSuperAdmin
                ? requestedCompanyId
                : (currentUser.getCompany() != null ? currentUser.getCompany().getId() : null);

        Instant now = Instant.now();
        boolean anyRelevantTrackerOnline = false;
        String displayHost = "";
        int displayPort = 1099;
        Instant latestSync = null;
        List<StationDto> visibleStations = new ArrayList<>();

        for (TrackerClusterState cluster : trackerClusters.values()) {
            boolean online = cluster.lastSyncTime != null
                    && Duration.between(cluster.lastSyncTime, now).getSeconds() <= 15;
            if (!online) continue;

            List<StationDto> matchingStations = cluster.stations.stream()
                    .filter(st -> effectiveCompanyId == null || Objects.equals(st.companyId(), effectiveCompanyId))
                    .toList();

            boolean trackerBelongsToScope = effectiveCompanyId == null
                    || !matchingStations.isEmpty()
                    || cluster.knownCompanyIds.contains(effectiveCompanyId)
                    || (cluster.stations.isEmpty() && cluster.knownCompanyIds.isEmpty());

            if (trackerBelongsToScope) {
                anyRelevantTrackerOnline = true;
                if (latestSync == null || cluster.lastSyncTime.isAfter(latestSync)) {
                    latestSync = cluster.lastSyncTime;
                    displayHost = cluster.trackerHost;
                    displayPort = cluster.rmiPort;
                }
                visibleStations.addAll(matchingStations);
            }
        }

        List<SharedRecipeIndex> recipes = effectiveCompanyId != null
                ? recipeRepo.findTop100ByCompanyIdOrderByUpdatedAtDesc(effectiveCompanyId)
                : recipeRepo.findTop100ByOrderByUpdatedAtDesc();

        List<BakeryStationLog> logs = effectiveCompanyId != null
                ? logRepo.findTop50ByCompanyIdOrderByCreatedAtDesc(effectiveCompanyId)
                : logRepo.findTop50ByOrderByCreatedAtDesc();

        int pendingCount = countPendingDirectives(effectiveCompanyId);
        String scopedCompanyName = effectiveCompanyId != null
                ? resolveCompanyName(effectiveCompanyId, visibleStations)
                : "Tất cả Tiệm Bánh";

        Map<String, Object> res = new HashMap<>();
        res.put("trackerOnline", anyRelevantTrackerOnline);
        res.put("trackerHost", displayHost);
        res.put("rmiPort", displayPort);
        res.put("lastSyncAt", latestSync != null ? latestSync.toString() : null);
        res.put("onlineStations", visibleStations);
        res.put("sharedRecipes", recipes);
        res.put("recentLogs", logs);
        res.put("pendingDirectiveCount", pendingCount);
        res.put("scopedCompanyId", effectiveCompanyId);
        res.put("scopedCompanyName", scopedCompanyName);
        return res;
    }

    @Transactional
    public Map<String, Object> queueAdminDirective(String message, Long requestedCompanyId) {
        User admin = requireStaffOrAdmin();
        if (message == null || message.isBlank()) {
            throw new IllegalArgumentException("Nội dung thông báo không được để trống");
        }

        boolean isSuperAdmin = accessService.isAdmin(admin);
        Long targetCompanyId;
        if (!isSuperAdmin) {
            targetCompanyId = admin.getCompany() != null ? admin.getCompany().getId() : GLOBAL_DIRECTIVE_BUCKET;
        } else {
            targetCompanyId = requestedCompanyId != null ? requestedCompanyId : GLOBAL_DIRECTIVE_BUCKET;
        }

        String targetCompanyName = Objects.equals(targetCompanyId, GLOBAL_DIRECTIVE_BUCKET)
                ? "Toàn hệ thống"
                : resolveCompanyName(targetCompanyId, List.of());

        String formatted = message.trim() + " — (" + admin.getName() + ")";
        TargetedDirective envelope = new TargetedDirective(
                Objects.equals(targetCompanyId, GLOBAL_DIRECTIVE_BUCKET) ? null : targetCompanyId,
                targetCompanyName,
                formatted
        );
        directivesByCompany.computeIfAbsent(targetCompanyId, k -> new ConcurrentLinkedQueue<>()).offer(envelope);

        BakeryStationLog log = new BakeryStationLog();
        log.setTrackerHost("WEB_ADMIN");
        log.setCompanyId(Objects.equals(targetCompanyId, GLOBAL_DIRECTIVE_BUCKET) ? null : targetCompanyId);
        log.setCompanyName(targetCompanyName);
        log.setEventType("ADMIN_DIRECTIVE");
        log.setDetail("[" + targetCompanyName + "] " + admin.getName() + " phát thông báo xuống xưởng: \"" + message.trim() + "\"");
        log.setActiveStationCount(countLiveStations(Objects.equals(targetCompanyId, GLOBAL_DIRECTIVE_BUCKET) ? null : targetCompanyId));
        log.setSharedRecipeCount(Objects.equals(targetCompanyId, GLOBAL_DIRECTIVE_BUCKET)
                ? (int) recipeRepo.count()
                : (int) recipeRepo.countByCompanyId(targetCompanyId));
        logRepo.save(log);

        messagingTemplate.convertAndSend("/topic/bakery-mesh", "REFRESH");

        return Map.of(
                "queued", true,
                "directive", formatted,
                "companyId", Objects.equals(targetCompanyId, GLOBAL_DIRECTIVE_BUCKET) ? 0L : targetCompanyId,
                "companyName", targetCompanyName,
                "pendingCount", directivesByCompany.get(targetCompanyId).size()
        );
    }

    private int countPendingDirectives(Long companyId) {
        if (companyId == null) {
            return directivesByCompany.values().stream().mapToInt(Queue::size).sum();
        }
        int own = directivesByCompany.getOrDefault(companyId, new ConcurrentLinkedQueue<>()).size();
        int global = directivesByCompany.getOrDefault(GLOBAL_DIRECTIVE_BUCKET, new ConcurrentLinkedQueue<>()).size();
        return own + global;
    }

    private int countLiveStations(Long companyId) {
        Instant now = Instant.now();
        int count = 0;
        for (TrackerClusterState cluster : trackerClusters.values()) {
            if (cluster.lastSyncTime == null || Duration.between(cluster.lastSyncTime, now).getSeconds() > 15) continue;
            for (StationDto st : cluster.stations) {
                if (companyId == null || Objects.equals(st.companyId(), companyId)) {
                    count++;
                }
            }
        }
        return count;
    }

    private String resolveCompanyName(Long companyId, List<StationDto> fallbackStations) {
        if (companyId != null) {
            Optional<Company> comp = companyRepo.findById(companyId);
            if (comp.isPresent() && comp.get().getName() != null) {
                return comp.get().getName();
            }
        }
        for (StationDto st : fallbackStations) {
            if (st.companyName() != null && !st.companyName().isBlank()) {
                return st.companyName();
            }
        }
        return "Xưởng bánh";
    }

    private User requireStaffOrAdmin() {
        User user = accessService.currentUser();
        if (!accessService.hasAnyPermission(user)) {
            throw new AccessDeniedException("Chỉ Quản trị viên / Quản lý tiệm bánh mới được truy cập Mạng xưởng bánh");
        }
        return user;
    }
}
