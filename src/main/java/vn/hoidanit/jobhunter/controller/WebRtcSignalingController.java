package vn.hoidanit.jobhunter.controller;

import org.springframework.http.ResponseEntity;
import org.springframework.messaging.handler.annotation.DestinationVariable;
import org.springframework.messaging.handler.annotation.MessageMapping;
import org.springframework.messaging.handler.annotation.Payload;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.web.bind.annotation.*;
import vn.hoidanit.jobhunter.domain.Resume;
import vn.hoidanit.jobhunter.domain.User;
import vn.hoidanit.jobhunter.repository.ResumeRepository;
import vn.hoidanit.jobhunter.service.AccessService;
import vn.hoidanit.jobhunter.util.annotation.ApiMessage;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Signaling Server cho phỏng vấn Video Call & Gửi tệp trực tiếp P2P trên trình duyệt (WebRTC):
 * - Giai đoạn bắt tay (Control Plane): Dùng WebSocket STOMP chuyển tiếp SDP Offer/Answer & ICE Candidate.
 * - Giai đoạn truyền tải (Data Plane): 2 trình duyệt nối thẳng P2P qua UDP/DTLS & RTCDataChannel!
 */
@RestController
public class WebRtcSignalingController {

    private final SimpMessagingTemplate messagingTemplate;
    private final ResumeRepository resumeRepository;
    private final AccessService accessService;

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
                && Objects.equals(resume.getJob().getCompany().getId(), currentUser.getCompany().getId());

        if (!isCandidate && !isCompanyHr && !accessService.isAdmin(currentUser)) {
            throw new AccessDeniedException("Bạn không có quyền tham gia phòng phỏng vấn của hồ sơ này");
        }

        Map<String, Object> info = new HashMap<>();
        info.put("roomId", "resume-" + resume.getId());
        info.put("resumeId", resume.getId());
        info.put("candidateEmail", resume.getEmail());
        info.put("candidateName", resume.getUser() != null ? resume.getUser().getName() : resume.getEmail());
        info.put("jobName", resume.getJob() != null ? resume.getJob().getName() : "Vị trí làm bánh");
        info.put("companyName", resume.getJob() != null && resume.getJob().getCompany() != null
                ? resume.getJob().getCompany().getName() : "Sweetybynhi Bakery");
        info.put("interviewDate", resume.getInterviewDate());
        info.put("interviewTime", resume.getInterviewTime());
        info.put("participantRole", isCandidate ? "CANDIDATE" : "INTERVIEWER");
        info.put("iceServers", List.of(
                Map.of("urls", "stun:stun.l.google.com:19302"),
                Map.of("urls", "stun:stun1.l.google.com:19302")
        ));
        return ResponseEntity.ok(info);
    }

    /**
     * Chuyển tiếp tín hiệu bắt tay WebRTC (offer / answer / ice-candidate / ready / leave)
     * giữa các thành viên trong cùng 1 phòng phỏng vấn.
     */
    @MessageMapping("/webrtc/{roomId}")
    public void relaySignal(@DestinationVariable("roomId") String roomId,
                            @Payload Map<String, Object> signalPayload) {
        messagingTemplate.convertAndSend("/topic/webrtc/" + roomId, signalPayload);
    }
}
