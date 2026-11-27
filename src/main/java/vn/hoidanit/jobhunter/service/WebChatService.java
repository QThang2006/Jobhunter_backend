package vn.hoidanit.jobhunter.service;

import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import vn.hoidanit.jobhunter.domain.Job;
import vn.hoidanit.jobhunter.domain.Resume;
import vn.hoidanit.jobhunter.domain.User;
import vn.hoidanit.jobhunter.domain.WebChatMessage;
import vn.hoidanit.jobhunter.repository.JobRepository;
import vn.hoidanit.jobhunter.repository.ResumeRepository;
import vn.hoidanit.jobhunter.repository.UserRepository;
import vn.hoidanit.jobhunter.repository.WebChatMessageRepository;

import java.time.Instant;
import java.util.*;

/**
 * Dịch vụ Chat Messenger trên Web (Mô hình Client-Server qua WebSocket STOMP & PostgreSQL)
 * kết nối trực tiếp Nhà tuyển dụng (HR / Quản lý tiệm bánh) với Ứng viên.
 */
@Service
public class WebChatService {

    public record ContactSummary(
            Long userId,
            String name,
            String email,
            String roleName,
            String companyName,
            String lastMessage,
            Instant lastMessageAt,
            long unreadCount
    ) {}

    public record SendChatRequest(
            Long receiverId,
            Long jobId,
            String content
    ) {}

    private final WebChatMessageRepository chatRepo;
    private final UserRepository userRepo;
    private final JobRepository jobRepo;
    private final ResumeRepository resumeRepo;
    private final AccessService accessService;
    private final SimpMessagingTemplate messagingTemplate;

    public WebChatService(WebChatMessageRepository chatRepo,
                          UserRepository userRepo,
                          JobRepository jobRepo,
                          ResumeRepository resumeRepo,
                          AccessService accessService,
                          SimpMessagingTemplate messagingTemplate) {
        this.chatRepo = chatRepo;
        this.userRepo = userRepo;
        this.jobRepo = jobRepo;
        this.resumeRepo = resumeRepo;
        this.accessService = accessService;
        this.messagingTemplate = messagingTemplate;
    }

    @Transactional(readOnly = true)
    public List<ContactSummary> getContactsForCurrentUser() {
        User me = accessService.currentUser();
        List<WebChatMessage> allMessages = chatRepo.findAllInvolvingUser(me.getId());

        Map<Long, WebChatMessage> latestByPartner = new LinkedHashMap<>();
        Map<Long, Long> unreadByPartner = new HashMap<>();

        for (WebChatMessage msg : allMessages) {
            Long partnerId = Objects.equals(msg.getSenderId(), me.getId()) ? msg.getReceiverId() : msg.getSenderId();
            if (partnerId == null || Objects.equals(partnerId, me.getId())) continue;
            latestByPartner.putIfAbsent(partnerId, msg);
            if (Objects.equals(msg.getReceiverId(), me.getId()) && !msg.isRead()) {
                unreadByPartner.merge(partnerId, 1L, Long::sum);
            }
        }

        // Bổ sung gợi ý liên hệ phù hợp nếu chưa từng nhắn (HR thấy ứng viên nộp đơn; Ứng viên thấy quản lý tiệm bánh)
        if (me.getCompany() != null) {
            for (Resume r : resumeRepo.findAll()) {
                if (r.getJob() != null && r.getJob().getCompany() != null
                        && Objects.equals(r.getJob().getCompany().getId(), me.getCompany().getId())
                        && r.getUser() != null && !Objects.equals(r.getUser().getId(), me.getId())) {
                    latestByPartner.putIfAbsent(r.getUser().getId(), null);
                }
            }
        }

        List<ContactSummary> contacts = new ArrayList<>();
        for (Map.Entry<Long, WebChatMessage> entry : latestByPartner.entrySet()) {
            User partner = userRepo.findById(entry.getKey()).orElse(null);
            if (partner == null) continue;
            WebChatMessage last = entry.getValue();
            contacts.add(new ContactSummary(
                    partner.getId(),
                    partner.getName() != null ? partner.getName() : partner.getEmail(),
                    partner.getEmail(),
                    partner.getRole() != null ? partner.getRole().getName() : "USER",
                    partner.getCompany() != null ? partner.getCompany().getName() : "",
                    last != null ? last.getContent() : "Bắt đầu cuộc trò chuyện...",
                    last != null ? last.getCreatedAt() : null,
                    unreadByPartner.getOrDefault(partner.getId(), 0L)
            ));
        }
        return contacts;
    }

    @Transactional
    public List<WebChatMessage> getConversation(Long partnerId) {
        User me = accessService.currentUser();
        chatRepo.markMessagesAsRead(me.getId(), partnerId);
        return chatRepo.findConversation(me.getId(), partnerId);
    }

    @Transactional
    public WebChatMessage sendMessage(SendChatRequest req) {
        User me = accessService.currentUser();
        if (req.receiverId() == null) {
            throw new IllegalArgumentException("Thiếu người nhận tin nhắn");
        }
        if (req.content() == null || req.content().trim().isEmpty()) {
            throw new IllegalArgumentException("Nội dung tin nhắn không được để trống");
        }
        User receiver = userRepo.findById(req.receiverId())
                .orElseThrow(() -> new IllegalArgumentException("Không tìm thấy người nhận"));

        WebChatMessage msg = new WebChatMessage();
        msg.setSenderId(me.getId());
        msg.setSenderName(me.getName() != null ? me.getName() : me.getEmail());
        msg.setSenderEmail(me.getEmail());
        msg.setReceiverId(receiver.getId());
        msg.setReceiverName(receiver.getName() != null ? receiver.getName() : receiver.getEmail());
        msg.setReceiverEmail(receiver.getEmail());
        msg.setContent(req.content().trim());

        if (req.jobId() != null) {
            jobRepo.findById(req.jobId()).ifPresent(job -> {
                msg.setJobId(job.getId());
                msg.setJobName(job.getName());
            });
        }

        WebChatMessage saved = chatRepo.save(msg);
        messagingTemplate.convertAndSend("/topic/web-chat/" + receiver.getId(), saved);
        if (!Objects.equals(me.getId(), receiver.getId())) {
            messagingTemplate.convertAndSend("/topic/web-chat/" + me.getId(), saved);
        }
        return saved;
    }

    @Transactional(readOnly = true)
    public ContactSummary resolveRecruiterForJob(Long jobId) {
        User me = accessService.currentUser();
        Job job = jobRepo.findById(jobId)
                .orElseThrow(() -> new IllegalArgumentException("Không tìm thấy tin tuyển dụng"));

        User recruiter = null;
        if (job.getCreatedBy() != null && !job.getCreatedBy().isBlank()) {
            recruiter = userRepo.findByEmail(job.getCreatedBy());
        }
        if (recruiter == null && job.getCompany() != null) {
            recruiter = userRepo.findAll().stream()
                    .filter(u -> u.getCompany() != null && Objects.equals(u.getCompany().getId(), job.getCompany().getId())
                            && !Objects.equals(u.getId(), me.getId())
                            && u.getRole() != null && !"USER".equalsIgnoreCase(u.getRole().getName()))
                    .findFirst()
                    .orElse(null);
        }
        if (recruiter == null) {
            recruiter = userRepo.findAll().stream()
                    .filter(u -> u.getRole() != null && "SUPER_ADMIN".equalsIgnoreCase(u.getRole().getName())
                            && !Objects.equals(u.getId(), me.getId()))
                    .findFirst()
                    .orElse(null);
        }
        if (recruiter == null) {
            throw new IllegalStateException("Chưa tìm thấy nhân sự phụ trách tuyển dụng cho vị trí này.");
        }

        return new ContactSummary(
                recruiter.getId(),
                recruiter.getName() != null ? recruiter.getName() : recruiter.getEmail(),
                recruiter.getEmail(),
                recruiter.getRole() != null ? recruiter.getRole().getName() : "HR",
                job.getCompany() != null ? job.getCompany().getName() : "Tiệm bánh",
                "Trao đổi về vị trí: " + job.getName(),
                null,
                0L
        );
    }

    @Transactional(readOnly = true)
    public long countTotalUnread() {
        User me = accessService.currentUser();
        return chatRepo.countByReceiverIdAndIsReadFalse(me.getId());
    }
}
