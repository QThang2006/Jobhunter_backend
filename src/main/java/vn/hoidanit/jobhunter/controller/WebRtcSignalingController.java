package vn.hoidanit.jobhunter.controller;

import org.springframework.context.event.EventListener;
import org.springframework.http.ResponseEntity;
import org.springframework.messaging.handler.annotation.DestinationVariable;
import org.springframework.messaging.handler.annotation.MessageMapping;
import org.springframework.messaging.handler.annotation.Payload;
import org.springframework.messaging.simp.SimpMessageHeaderAccessor;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.socket.messaging.SessionDisconnectEvent;
import vn.hoidanit.jobhunter.domain.Resume;
import vn.hoidanit.jobhunter.domain.User;
import vn.hoidanit.jobhunter.repository.ResumeRepository;
import vn.hoidanit.jobhunter.service.AccessService;
import vn.hoidanit.jobhunter.util.annotation.ApiMessage;

import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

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

    private record ParticipantSlot(String senderInstance, String simpSessionId, Instant lastSeen) {}

    private final SimpMessagingTemplate messagingTemplate;
    private final ResumeRepository resumeRepository;
    private final AccessService accessService;

    // roomId -> (senderInstance -> ParticipantSlot)
    private final Map<String, Map<String, ParticipantSlot>> activeRooms = new ConcurrentHashMap<>();

    public WebRtcSignalingController(SimpMessagingTemplate messagingTemplate,
                                     ResumeRepository resumeRepository,
                                     AccessService accessService) {
        this.messagingTemplate = messagingTemplate;
        this.resumeRepository = resumeRepository;
        this.accessService = accessService;
    }

    @GetMapping("/api/v1/webrtc/room/{resumeId}")
    @ApiMessage("Lấy thông tin phòng phỏng vấn P2P WebRTC")
    public ResponseEntity<Map<String, Object>> getInterviewRoom(@PathVariable("resumeId") Long resumeId) {
        User currentUser = accessService.currentUser();
        Resume resume = resumeRepository.findById(resumeId)
                .orElseThrow(() -> new IllegalArgumentException("Không tìm thấy hồ sơ ứng tuyển #" + resumeId));

        boolean isCandidate = (resume.getUser() != null && Objects.equals(resume.getUser().getId(), currentUser.getId()))
                || currentUser.getEmail().equalsIgnoreCase(resume.getEmail());
        boolean isCompanyHr = resume.getJob() != null && resume.getJob().getCompany() != null
                && currentUser.getCompany() != null
                && Objects.equals(resume.getJob().getCompany().getId(), currentUser.getCompany().getId())
                && accessService.hasAnyPermission(currentUser);

        if (!isCandidate && !isCompanyHr && !accessService.isAdmin(currentUser)) {
            throw new AccessDeniedException("Bạn không có quyền tham gia phòng phỏng vấn của hồ sơ này");
        }

        String roomId = "resume-" + resume.getId();
        int activeCount = getActiveParticipantCount(roomId);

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
        info.put("participantRole", isCandidate ? "CANDIDATE" : "INTERVIEWER");
        info.put("activeParticipants", activeCount);
        info.put("maxParticipants", MAX_PARTICIPANTS_PER_ROOM);
        info.put("roomFull", activeCount >= MAX_PARTICIPANTS_PER_ROOM);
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
        String simpSessionId = headerAccessor != null ? headerAccessor.getSessionId() : null;

        if (senderInstance.isBlank()) {
            return;
        }

        Map<String, ParticipantSlot> room = activeRooms.computeIfAbsent(roomId, k -> new ConcurrentHashMap<>());
        Instant now = Instant.now();

        synchronized (room) {
            purgeExpiredLocked(room, now);

            if ("peer-ready".equals(type)) {
                if (!room.containsKey(senderInstance) && room.size() >= MAX_PARTICIPANTS_PER_ROOM) {
                    Map<String, Object> rejectPayload = new HashMap<>();
                    rejectPayload.put("type", "room-full");
                    rejectPayload.put("targetInstance", senderInstance);
                    rejectPayload.put("maxParticipants", MAX_PARTICIPANTS_PER_ROOM);
                    rejectPayload.put("message", "Phòng phỏng vấn 1-1 này hiện đã đủ 2 người tham gia. Vui lòng thử lại khi có một bên rời phòng.");
                    messagingTemplate.convertAndSend("/topic/webrtc/" + roomId, rejectPayload);
                    return;
                }
                room.put(senderInstance, new ParticipantSlot(senderInstance, simpSessionId, now));
            } else if ("peer-heartbeat".equals(type)) {
                if (room.containsKey(senderInstance)) {
                    room.put(senderInstance, new ParticipantSlot(senderInstance, simpSessionId, now));
                }
                return; // heartbeat chỉ dùng giữ slot phía server, không cần broadcast ra client
            } else if ("peer-leave".equals(type)) {
                boolean existed = room.remove(senderInstance) != null;
                if (room.isEmpty()) {
                    activeRooms.remove(roomId, room);
                }
                if (!existed) {
                    return; // Người thứ 3 bị từ chối rời đi thì không làm ảnh hưởng 2 người đang gọi
                }
            } else {
                // Chỉ cho phép các peer đã được cấp slot trong phòng gửi offer / answer / ice-candidate
                if (!room.containsKey(senderInstance)) {
                    return;
                }
                room.put(senderInstance, new ParticipantSlot(senderInstance, simpSessionId, now));
            }
        }

        messagingTemplate.convertAndSend("/topic/webrtc/" + roomId, signalPayload);
    }

    /**
     * Tự động dọn slot khi trình duyệt tắt tab đột ngột hoặc rớt kết nối WebSocket.
     */
    @EventListener
    public void handleWebSocketDisconnect(SessionDisconnectEvent event) {
        String disconnectedSessionId = event.getSessionId();
        if (disconnectedSessionId == null) return;

        for (Map.Entry<String, Map<String, ParticipantSlot>> entry : activeRooms.entrySet()) {
            String roomId = entry.getKey();
            Map<String, ParticipantSlot> room = entry.getValue();
            List<String> removedInstances = new ArrayList<>();

            synchronized (room) {
                Iterator<Map.Entry<String, ParticipantSlot>> it = room.entrySet().iterator();
                while (it.hasNext()) {
                    Map.Entry<String, ParticipantSlot> slotEntry = it.next();
                    if (Objects.equals(disconnectedSessionId, slotEntry.getValue().simpSessionId())) {
                        removedInstances.add(slotEntry.getKey());
                        it.remove();
                    }
                }
                if (room.isEmpty()) {
                    activeRooms.remove(roomId, room);
                }
            }

            for (String instanceId : removedInstances) {
                Map<String, Object> leaveNotice = Map.of(
                        "type", "peer-leave",
                        "senderInstance", instanceId
                );
                messagingTemplate.convertAndSend("/topic/webrtc/" + roomId, leaveNotice);
            }
        }
    }

    private int getActiveParticipantCount(String roomId) {
        Map<String, ParticipantSlot> room = activeRooms.get(roomId);
        if (room == null) return 0;
        synchronized (room) {
            purgeExpiredLocked(room, Instant.now());
            if (room.isEmpty()) {
                activeRooms.remove(roomId, room);
                return 0;
            }
            return room.size();
        }
    }

    private void purgeExpiredLocked(Map<String, ParticipantSlot> room, Instant now) {
        room.entrySet().removeIf(e -> Duration.between(e.getValue().lastSeen(), now).compareTo(PARTICIPANT_TIMEOUT) > 0);
    }
}
