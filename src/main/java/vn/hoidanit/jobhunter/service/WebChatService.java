package vn.hoidanit.jobhunter.service;

import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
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

        // Bổ sung gợi ý liên hệ phù hợp nếu chưa từng nhắn:
        // - HR / Quản lý tiệm bánh: thấy các ứng viên đã nộp đơn vào tiệm của mình
        // - Ứng viên: thấy HR / Quản lý tiệm bánh của các tin tuyển dụng mình đã nộp đơn
        if (me.getCompany() != null) {
            for (Resume r : resumeRepo.findAll()) {
                if (r.getJob() != null && r.getJob().getCompany() != null
                        && Objects.equals(r.getJob().getCompany().getId(), me.getCompany().getId())
                        && r.getUser() != null && !Objects.equals(r.getUser().getId(), me.getId())) {
                    latestByPartner.putIfAbsent(r.getUser().getId(), null);
                }
            }
        } else if (!accessService.isAdmin(me)) {
            for (Resume r : resumeRepo.findByUserId(me.getId())) {
                if (r.getJob() != null) {
                    User recruiter = findRecruiterForJob(r.getJob(), me);
                    if (recruiter != null && !Objects.equals(recruiter.getId(), me.getId())) {
                        latestByPartner.putIfAbsent(recruiter.getId(), null);
                    }
                }
            }
        }

        List<ContactSummary> contacts = new ArrayList<>();
        for (Map.Entry<Long, WebChatMessage> entry : latestByPartner.entrySet()) {
            User partner = userRepo.findById(entry.getKey()).orElse(null);
            if (partner == null || Objects.equals(partner.getId(), me.getId())) continue;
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
    public long markConversationAsRead(Long partnerId) {
        User me = accessService.currentUser();
        chatRepo.markMessagesAsRead(me.getId(), partnerId);
        return chatRepo.countByReceiverIdAndIsReadFalse(me.getId());
    }

    @Transactional
    public WebChatMessage sendMessage(SendChatRequest req) {
        User me = accessService.currentUser();
        if (req.receiverId() == null) {
            throw new IllegalArgumentException("Thiếu người nhận tin nhắn");
        }
        if (Objects.equals(me.getId(), req.receiverId())) {
            throw new IllegalArgumentException("Không thể tự gửi tin nhắn cho chính mình");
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

        WebChatMessage saved = chatRepo.saveAndFlush(msg);
        Long receiverId = receiver.getId();
        Long senderId = me.getId();

        Runnable publishStomp = () -> {
            messagingTemplate.convertAndSend("/topic/web-chat/" + receiverId, saved);
            if (!Objects.equals(senderId, receiverId)) {
                messagingTemplate.convertAndSend("/topic/web-chat/" + senderId, saved);
            }
        };

        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    publishStomp.run();
                }
            });
        } else {
            publishStomp.run();
        }
        return saved;
    }

    @Transactional(readOnly = true)
    public ContactSummary resolveRecruiterForJob(Long jobId) {
        User me = accessService.currentUser();
        Job job = jobRepo.findById(jobId)
                .orElseThrow(() -> new IllegalArgumentException("Không tìm thấy tin tuyển dụng"));

        // Kiểm tra trường hợp chính nhân sự tiệm bánh đang bấm vào tin tuyển dụng do tiệm mình đăng
        boolean isSameCompanyStaff = me.getCompany() != null && job.getCompany() != null
                && Objects.equals(me.getCompany().getId(), job.getCompany().getId())
                && isActiveStaffRole(me);

        User recruiter = findRecruiterForJob(job, me);
        if (recruiter == null) {
            if (isSameCompanyStaff || (job.getCreatedBy() != null && job.getCreatedBy().equalsIgnoreCase(me.getEmail()))) {
                throw new IllegalArgumentException("Bạn đang là nhân sự phụ trách tin tuyển dụng này. Hãy mở biểu tượng Tin nhắn trên thanh tiêu đề để trao đổi với ứng viên.");
            }
            throw new IllegalArgumentException("Chưa tìm thấy nhân sự phụ trách tuyển dụng cho vị trí này.");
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

    /**
     * Tìm nhân sự phụ trách tin tuyển dụng theo thứ tự ưu tiên chặt chẽ (luôn loại trừ chính người gọi):
     * 1. Người tạo tin thuộc đúng tiệm bánh của tin đăng (HR trực tiếp đăng)
     * 2. Nhân sự / HR bất kỳ đang hoạt động thuộc đúng tiệm bánh của tin đăng (ưu tiên hơn SUPER_ADMIN tạo hộ)
     * 3. Người tạo tin (nếu tiệm bánh chưa có tài khoản HR riêng)
     * 4. Fallback về SUPER_ADMIN đang hoạt động
     */
    private User findRecruiterForJob(Job job, User requester) {
        Long requesterId = requester != null ? requester.getId() : null;
        Long jobCompanyId = job.getCompany() != null ? job.getCompany().getId() : null;

        User creator = null;
        if (job.getCreatedBy() != null && !job.getCreatedBy().isBlank()) {
            creator = userRepo.findByEmail(job.getCreatedBy());
        }

        // Ưu tiên 1: Người tạo tin là nhân sự của chính tiệm bánh đó và khác requester
        if (creator != null
                && !Objects.equals(creator.getId(), requesterId)
                && isActiveStaffRole(creator)
                && jobCompanyId != null
                && creator.getCompany() != null
                && Objects.equals(creator.getCompany().getId(), jobCompanyId)) {
            return creator;
        }

        // Ưu tiên 2: Nhân sự/HR thuộc đúng tiệm bánh của tin tuyển dụng (kể cả khi SUPER_ADMIN tạo tin giúp tiệm)
        if (jobCompanyId != null) {
            List<User> companyUsers = userRepo.findByCompany(job.getCompany());
            User companyHr = companyUsers.stream()
                    .filter(u -> !Objects.equals(u.getId(), requesterId) && isActiveStaffRole(u))
                    .findFirst()
                    .orElse(null);
            if (companyHr != null) {
                return companyHr;
            }
        }

        // Ưu tiên 3: Người tạo tin (nếu không phải chính requester và đang hoạt động)
        if (creator != null
                && !Objects.equals(creator.getId(), requesterId)
                && creator.getRole() != null && creator.getRole().isActive()) {
            return creator;
        }

        // Ưu tiên 4: Fallback về SUPER_ADMIN nếu không phải chính requester
        return userRepo.findAll().stream()
                .filter(u -> u.getRole() != null && u.getRole().isActive()
                        && "SUPER_ADMIN".equalsIgnoreCase(u.getRole().getName())
                        && !Objects.equals(u.getId(), requesterId))
                .findFirst()
                .orElse(null);
    }

    private boolean isActiveStaffRole(User u) {
        return u != null && u.getRole() != null && u.getRole().isActive()
                && !"USER".equalsIgnoreCase(u.getRole().getName());
    }

    @Transactional(readOnly = true)
    public long countTotalUnread() {
        User me = accessService.currentUser();
        return chatRepo.countByReceiverIdAndIsReadFalse(me.getId());
    }
}
