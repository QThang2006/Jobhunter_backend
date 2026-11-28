package vn.hoidanit.jobhunter.controller;

import org.springframework.context.event.EventListener;
import org.springframework.http.ResponseEntity;
import org.springframework.messaging.handler.annotation.DestinationVariable;
import org.springframework.messaging.handler.annotation.MessageMapping;
import org.springframework.messaging.handler.annotation.Payload;
import org.springframework.messaging.simp.SimpMessageHeaderAccessor;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.socket.messaging.SessionDisconnectEvent;
import vn.hoidanit.jobhunter.domain.Resume;
import vn.hoidanit.jobhunter.domain.User;
import vn.hoidanit.jobhunter.repository.ResumeRepository;
import vn.hoidanit.jobhunter.service.AccessService;
import vn.hoidanit.jobhunter.service.InterviewRoomAccess;
import vn.hoidanit.jobhunter.service.InterviewRoomAccess.ParticipantRole;
import vn.hoidanit.jobhunter.util.annotation.ApiMessage;

import java.time.Duration;
import java.time.Instant;
import java.util.*;

/**
 * Signaling Server cho phỏng vấn Video Call & Gửi tệp trực tiếp P2P trên trình duyệt (WebRTC):
 * - Giai đoạn bắt tay (Control Plane): Dùng WebSocket STOMP chuyển tiếp SDP Offer/Answer & ICE Candidate.
 * - Giai đoạn truyền tải (Data Plane): 2 trình duyệt nối thẳng P2P qua UDP/DTLS & RTCDataChannel.
 * - Giới hạn chặt tối đa 2 người/phòng (phỏng vấn 1-1: 1 HR ↔ 1 Ứng viên), tự động giải phóng slot khi rời phòng hoặc mất kết nối WebSocket.
 */
@RestController
public class WebRtcSignalingController {

    private static final int MAX_PARTICIPANTS_PER_ROOM = 2;
    private static final Duration PARTICIPANT_TIMEOUT = Duration.ofSeconds(45);

    private record ParticipantSlot(String senderInstance, String simpSessionId, Instant lastSeen) {
        boolean matches(String instance, String session) {
            return senderInstance.equals(instance) && simpSessionId.equals(session);
        }
    }

    private enum SignalResult { RELAY, IGNORE, ROOM_FULL }

    private final SimpMessagingTemplate messagingTemplate;
    private final ResumeRepository resumeRepository;
    private final AccessService accessService;
    private final InterviewRoomAccess interviewRooms;

    // Synchronize updates, including removal of empty rooms, on activeRooms.
    private final Map<String, Map<ParticipantRole, ParticipantSlot>> activeRooms = new HashMap<>();

    public WebRtcSignalingController(SimpMessagingTemplate messagingTemplate,
                                     ResumeRepository resumeRepository,
                                     AccessService accessService,
                                     InterviewRoomAccess interviewRooms) {
        this.messagingTemplate = messagingTemplate;
        this.resumeRepository = resumeRepository;
        this.accessService = accessService;
        this.interviewRooms = interviewRooms;
    }

    @GetMapping("/api/v1/webrtc/room/{resumeId}")
    @ApiMessage("Lấy thông tin phòng phỏng vấn P2P WebRTC")
    public ResponseEntity<Map<String, Object>> getInterviewRoom(@PathVariable("resumeId") Long resumeId) {
        User currentUser = accessService.currentUser();
        Resume resume = resumeRepository.findById(resumeId)
                .orElseThrow(() -> new IllegalArgumentException("Không tìm thấy hồ sơ ứng tuyển #" + resumeId));

        ParticipantRole role = interviewRooms.requireParticipant(resume, currentUser);

        String roomId = "resume-" + resume.getId();
        Map<ParticipantRole, ParticipantSlot> slots = getActiveSlots(roomId);

        Map<String, Object> info = new HashMap<>();
        info.put("roomId", roomId);
        info.put("resumeId", resume.getId());
        info.put("candidateEmail", resume.getEmail());
        info.put("candidateName", resume.getUser() != null ? resume.getUser().getName() : resume.getEmail());
        info.put("jobName", resume.getJob() != null ? resume.getJob().getName() : "Vị trí làm bánh");
        info.put("companyName", resume.getJob() != null && resume.getJob().getCompany() != null
                ? resume.getJob().getCompany().getName() : "Sweetybynhi Bakery");
        info.put("interviewDate", resume.getInterviewDate());
        info.put("interviewTime", resume.getInterviewTime());
        info.put("participantRole", role.name());
        info.put("activeParticipants", slots.size());
        info.put("maxParticipants", MAX_PARTICIPANTS_PER_ROOM);
        info.put("roomFull", slots.size() >= MAX_PARTICIPANTS_PER_ROOM);
        info.put("iceServers", List.of(
                Map.of("urls", "stun:stun.l.google.com:19302"),
                Map.of("urls", "stun:stun1.l.google.com:19302")
        ));
        return ResponseEntity.ok(info);
    }

    /**
     * Chuyển tiếp tín hiệu bắt tay WebRTC (peer-ready / offer / answer / ice-candidate / peer-heartbeat / peer-leave)
     * với cơ chế khóa cứng tối đa 2 người/phòng để người thứ 3 không thể phá cuộc gọi 1-1 đang diễn ra.
     */
    @MessageMapping("/webrtc/{roomId}")
    public void relaySignal(@DestinationVariable("roomId") String roomId,
                            @Payload Map<String, Object> signalPayload,
                            SimpMessageHeaderAccessor headerAccessor) {
        String type = Objects.toString(signalPayload.get("type"), "");
        String senderInstance = Objects.toString(signalPayload.get("senderInstance"), "");
        String simpSessionId = headerAccessor.getSessionId();
        Object rawRole = headerAccessor.getHeader(InterviewRoomAccess.PARTICIPANT_ROLE_HEADER);
        if (senderInstance.isBlank() || simpSessionId == null || !(rawRole instanceof ParticipantRole role)) {
            return;
        }

        SignalResult result = updateSlot(roomId, role, senderInstance, simpSessionId, type);
        if (result == SignalResult.ROOM_FULL) {
            messagingTemplate.convertAndSend("/topic/webrtc/" + roomId, Map.of(
                    "type", "room-full",
                    "targetInstance", senderInstance,
                    "maxParticipants", MAX_PARTICIPANTS_PER_ROOM,
                    "message", "Chỗ dành cho vai trò của bạn đang được sử dụng. Vui lòng thử lại khi chỗ đó được giải phóng."
            ));
        } else if (result == SignalResult.RELAY) {
            messagingTemplate.convertAndSend("/topic/webrtc/" + roomId, signalPayload);
        }
    }

    private SignalResult updateSlot(String roomId, ParticipantRole role, String instance, String session, String type) {
        synchronized (activeRooms) {
            Instant now = Instant.now();
            Map<ParticipantRole, ParticipantSlot> room = activeRooms.get(roomId);
            if (room != null) {
                purgeExpiredLocked(room, now);
                if (room.isEmpty()) {
                    activeRooms.remove(roomId);
                    room = null;
                }
            }
            ParticipantSlot slot = room == null ? null : room.get(role);
            if ("peer-ready".equals(type)) {
                if (slot != null && !slot.matches(instance, session)) {
                    // A different session cannot claim the current slot or reuse its instance.
                    return slot.senderInstance().equals(instance) ? SignalResult.IGNORE : SignalResult.ROOM_FULL;
                }
                if (room != null && room.entrySet().stream().anyMatch(entry -> entry.getKey() != role
                        && entry.getValue().senderInstance().equals(instance))) {
                    return SignalResult.IGNORE;
                }
                activeRooms.computeIfAbsent(roomId, id -> new EnumMap<>(ParticipantRole.class))
                        .put(role, new ParticipantSlot(instance, session, now));
                return SignalResult.RELAY;
            }
            if (slot == null || !slot.matches(instance, session)) return SignalResult.IGNORE;
            return switch (type) {
                case "peer-leave" -> {
                    room.remove(role);
                    if (room.isEmpty()) activeRooms.remove(roomId);
                    yield SignalResult.RELAY;
                }
                case "peer-heartbeat", "offer", "answer", "ice-candidate" -> {
                    room.put(role, new ParticipantSlot(instance, session, now));
                    yield "peer-heartbeat".equals(type) ? SignalResult.IGNORE : SignalResult.RELAY;
                }
                default -> SignalResult.IGNORE;
            };
        }
    }

    /**
     * Tự động dọn slot khi trình duyệt tắt tab đột ngột hoặc rớt kết nối WebSocket.
     */
    @EventListener
    public void handleWebSocketDisconnect(SessionDisconnectEvent event) {
        String disconnectedSessionId = event.getSessionId();
        if (disconnectedSessionId == null) return;

        Map<String, List<String>> removed = new HashMap<>();
        synchronized (activeRooms) {
            activeRooms.entrySet().removeIf(entry -> {
                entry.getValue().values().removeIf(slot -> {
                    if (!disconnectedSessionId.equals(slot.simpSessionId())) return false;
                    removed.computeIfAbsent(entry.getKey(), id -> new ArrayList<>()).add(slot.senderInstance());
                    return true;
                });
                return entry.getValue().isEmpty();
            });
        }
        removed.forEach((room, instances) -> instances.forEach(instance -> messagingTemplate.convertAndSend(
                "/topic/webrtc/" + room, Map.of("type", "peer-leave", "senderInstance", instance))));
    }

    private Map<ParticipantRole, ParticipantSlot> getActiveSlots(String roomId) {
        synchronized (activeRooms) {
            Map<ParticipantRole, ParticipantSlot> room = activeRooms.get(roomId);
            if (room == null) return Map.of();
            purgeExpiredLocked(room, Instant.now());
            if (room.isEmpty()) {
                activeRooms.remove(roomId);
            }
            return Map.copyOf(room);
        }
    }

    private void purgeExpiredLocked(Map<ParticipantRole, ParticipantSlot> room, Instant now) {
        room.entrySet().removeIf(e -> Duration.between(e.getValue().lastSeen(), now).compareTo(PARTICIPANT_TIMEOUT) > 0);
    }
}
