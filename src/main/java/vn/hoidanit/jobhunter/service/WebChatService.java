package vn.hoidanit.jobhunter.service;

import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import vn.hoidanit.jobhunter.domain.Company;
import vn.hoidanit.jobhunter.domain.Job;
import vn.hoidanit.jobhunter.domain.Resume;
import vn.hoidanit.jobhunter.domain.User;
import vn.hoidanit.jobhunter.domain.WebChatMessage;
import vn.hoidanit.jobhunter.repository.CompanyRepository;
import vn.hoidanit.jobhunter.repository.JobRepository;
import vn.hoidanit.jobhunter.repository.ResumeRepository;
import vn.hoidanit.jobhunter.repository.UserRepository;
import vn.hoidanit.jobhunter.repository.WebChatMessageRepository;

import java.time.Instant;
import java.util.*;

/**
 * Dịch vụ Hộp thư chung theo Tiệm bánh (Shared Inbox per Bakery)
 * theo mô hình Client-Server qua WebSocket STOMP & PostgreSQL:
 * - Mỗi cặp (companyId, candidateId) là 1 cuộc trò chuyện riêng 1-1.
 * - Tất cả HR đang hoạt động thuộc companyId đều cùng đọc & trả lời được.
 * - Khi HR bị giáng chức (USER) hoặc chuyển tiệm, quyền truy cập và luồng nhận WS bị thu hồi ngay lập tức.
 */
@Service
public class WebChatService {

    public static final String SENDER_CANDIDATE = "CANDIDATE";
    public static final String SENDER_BAKERY_STAFF = "BAKERY_STAFF";

    public record ContactSummary(
            Long userId,
            Long companyId,
            Long candidateId,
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
            Long companyId,
            Long candidateId,
            Long jobId,
            String content
    ) {}

    private final WebChatMessageRepository chatRepo;
    private final UserRepository userRepo;
    private final CompanyRepository companyRepo;
    private final JobRepository jobRepo;
    private final ResumeRepository resumeRepo;
    private final AccessService accessService;
    private final SimpMessagingTemplate messagingTemplate;

    public WebChatService(WebChatMessageRepository chatRepo,
                          UserRepository userRepo,
                          CompanyRepository companyRepo,
                          JobRepository jobRepo,
                          ResumeRepository resumeRepo,
                          AccessService accessService,
                          SimpMessagingTemplate messagingTemplate) {
        this.chatRepo = chatRepo;
        this.userRepo = userRepo;
        this.companyRepo = companyRepo;
        this.jobRepo = jobRepo;
        this.resumeRepo = resumeRepo;
        this.accessService = accessService;
        this.messagingTemplate = messagingTemplate;
    }

    @Transactional
    public void backfillLegacyMessages() {
        List<WebChatMessage> legacy = chatRepo.findByCompanyIdIsNull();
        if (legacy.isEmpty()) return;
        for (WebChatMessage msg : legacy) {
            User sender = msg.getSenderId() != null ? userRepo.findById(msg.getSenderId()).orElse(null) : null;
            User receiver = msg.getReceiverId() != null ? userRepo.findById(msg.getReceiverId()).orElse(null) : null;
            Job job = msg.getJobId() != null ? jobRepo.findById(msg.getJobId()).orElse(null) : null;

            Company company = null;
            if (job != null && job.getCompany() != null) {
                company = job.getCompany();
            } else if (sender != null && isActiveStaffRole(sender) && sender.getCompany() != null) {
                company = sender.getCompany();
            } else if (receiver != null && isActiveStaffRole(receiver) && receiver.getCompany() != null) {
                company = receiver.getCompany();
            }
            if (company == null) continue;

            boolean senderIsStaff = (sender != null) && (isActiveBakeryStaff(sender, company.getId()) || isSuperAdmin(sender));
            Long candId = senderIsStaff ? msg.getReceiverId() : msg.getSenderId();
            if (candId == null) continue;

            msg.setCompanyId(company.getId());
            msg.setCompanyName(company.getName());
            msg.setCandidateId(candId);
            msg.setSenderType(senderIsStaff ? SENDER_BAKERY_STAFF : SENDER_CANDIDATE);
        }
        chatRepo.saveAll(legacy);
    }

    @Transactional(readOnly = true)
    public List<ContactSummary> getContactsForCurrentUser() {
        User me = accessService.currentUser();

        // 1. HR / Quản lý tiệm bánh đang hoạt động -> Hộp thư chung của tiệm (mỗi dòng = 1 ứng viên)
        if (me.getCompany() != null && isActiveStaffRole(me)) {
            Long myCompanyId = me.getCompany().getId();
            String myCompanyName = me.getCompany().getName() != null ? me.getCompany().getName() : "Tiệm bánh";
            List<WebChatMessage> companyMsgs = chatRepo.findByCompanyIdOrderByCreatedAtDesc(myCompanyId);

            Map<Long, WebChatMessage> latestByCandidate = new LinkedHashMap<>();
            Map<Long, Long> unreadByCandidate = new HashMap<>();

            for (WebChatMessage msg : companyMsgs) {
                Long candId = msg.getCandidateId();
                if (candId == null || Objects.equals(candId, me.getId())) continue;
                latestByCandidate.putIfAbsent(candId, msg);
                if (SENDER_CANDIDATE.equals(msg.getSenderType()) && !msg.isRead()) {
                    unreadByCandidate.merge(candId, 1L, Long::sum);
                }
            }

            // Gợi ý các ứng viên đã nộp CV vào tiệm của mình
            for (Resume r : resumeRepo.findAll()) {
                if (r.getJob() != null && r.getJob().getCompany() != null
                        && Objects.equals(r.getJob().getCompany().getId(), myCompanyId)
                        && r.getUser() != null && !Objects.equals(r.getUser().getId(), me.getId())) {
                    latestByCandidate.putIfAbsent(r.getUser().getId(), null);
                }
            }

            List<ContactSummary> contacts = new ArrayList<>();
            for (Map.Entry<Long, WebChatMessage> entry : latestByCandidate.entrySet()) {
                User candidate = userRepo.findById(entry.getKey()).orElse(null);
                if (candidate == null) continue;
                WebChatMessage last = entry.getValue();
                String lastText = "Bắt đầu cuộc trò chuyện...";
                if (last != null) {
                    lastText = SENDER_BAKERY_STAFF.equals(last.getSenderType())
                            ? (last.getSenderName() + ": " + last.getContent())
                            : last.getContent();
                }
                contacts.add(new ContactSummary(
                        candidate.getId(),
                        myCompanyId,
                        candidate.getId(),
                        candidate.getName() != null ? candidate.getName() : candidate.getEmail(),
                        candidate.getEmail(),
                        "USER",
                        myCompanyName,
                        lastText,
                        last != null ? last.getCreatedAt() : null,
                        unreadByCandidate.getOrDefault(candidate.getId(), 0L)
                ));
            }
            sortContacts(contacts);
            return contacts;
        }

        // 2. SUPER_ADMIN không gắn tiệm -> Xem toàn bộ thread để hỗ trợ khi tiệm chưa có HR
        if (accessService.isAdmin(me)) {
            List<WebChatMessage> allMsgs = chatRepo.findByCompanyIdIsNotNullOrderByCreatedAtDesc();
            Map<String, WebChatMessage> latestByThread = new LinkedHashMap<>();
            Map<String, Long> unreadByThread = new HashMap<>();

            for (WebChatMessage msg : allMsgs) {
                if (msg.getCompanyId() == null || msg.getCandidateId() == null) continue;
                String key = msg.getCompanyId() + ":" + msg.getCandidateId();
                latestByThread.putIfAbsent(key, msg);
                if (SENDER_CANDIDATE.equals(msg.getSenderType()) && !msg.isRead()) {
                    unreadByThread.merge(key, 1L, Long::sum);
                }
            }

            List<ContactSummary> contacts = new ArrayList<>();
            for (Map.Entry<String, WebChatMessage> entry : latestByThread.entrySet()) {
                WebChatMessage last = entry.getValue();
                User candidate = userRepo.findById(last.getCandidateId()).orElse(null);
                Company company = companyRepo.findById(last.getCompanyId()).orElse(null);
                if (candidate == null || company == null) continue;
                contacts.add(new ContactSummary(
                        candidate.getId(),
                        company.getId(),
                        candidate.getId(),
                        candidate.getName() != null ? candidate.getName() : candidate.getEmail(),
                        candidate.getEmail(),
                        "USER",
                        company.getName() != null ? company.getName() : "Tiệm bánh",
                        last.getContent(),
                        last.getCreatedAt(),
                        unreadByThread.getOrDefault(entry.getKey(), 0L)
                ));
            }
            sortContacts(contacts);
            return contacts;
        }

        // 3. Ứng viên (hoặc nhân viên thường role USER) -> Mỗi dòng = 1 Tiệm bánh (Hộp thư chung của tiệm)
        List<WebChatMessage> myMsgs = chatRepo.findByCandidateIdOrderByCreatedAtDesc(me.getId());
        Map<Long, WebChatMessage> latestByCompany = new LinkedHashMap<>();
        Map<Long, Long> unreadByCompany = new HashMap<>();

        for (WebChatMessage msg : myMsgs) {
            if (msg.getCompanyId() == null) continue;
            latestByCompany.putIfAbsent(msg.getCompanyId(), msg);
            if (SENDER_BAKERY_STAFF.equals(msg.getSenderType()) && !msg.isRead()) {
                unreadByCompany.merge(msg.getCompanyId(), 1L, Long::sum);
            }
        }

        // Gợi ý các tiệm bánh mình đã nộp CV
        for (Resume r : resumeRepo.findByUserId(me.getId())) {
            if (r.getJob() != null && r.getJob().getCompany() != null) {
                latestByCompany.putIfAbsent(r.getJob().getCompany().getId(), null);
            }
        }

        List<ContactSummary> contacts = new ArrayList<>();
        for (Map.Entry<Long, WebChatMessage> entry : latestByCompany.entrySet()) {
            Company company = companyRepo.findById(entry.getKey()).orElse(null);
            if (company == null) continue;
            User repHr = findPrimaryActiveHr(company, me);
            WebChatMessage last = entry.getValue();
            String lastText = "Bắt đầu cuộc trò chuyện với tiệm bánh...";
            if (last != null) {
                lastText = SENDER_BAKERY_STAFF.equals(last.getSenderType())
                        ? (last.getSenderName() + ": " + last.getContent())
                        : ("Bạn: " + last.getContent());
            }
            contacts.add(new ContactSummary(
                    repHr != null ? repHr.getId() : company.getId(),
                    company.getId(),
                    me.getId(),
                    company.getName() != null ? company.getName() : "Tiệm bánh",
                    repHr != null ? repHr.getEmail() : "Hộp thư tuyển dụng",
                    "BAKERY_INBOX",
                    company.getName() != null ? company.getName() : "Tiệm bánh",
                    lastText,
                    last != null ? last.getCreatedAt() : null,
                    unreadByCompany.getOrDefault(company.getId(), 0L)
            ));
        }
        sortContacts(contacts);
        return contacts;
    }

    private void sortContacts(List<ContactSummary> contacts) {
        contacts.sort((a, b) -> {
            if (a.lastMessageAt() == null && b.lastMessageAt() == null) return 0;
            if (a.lastMessageAt() == null) return 1;
            if (b.lastMessageAt() == null) return -1;
            return b.lastMessageAt().compareTo(a.lastMessageAt());
        });
    }

    @Transactional
    public List<WebChatMessage> getThread(Long companyId, Long candidateId) {
        User me = accessService.currentUser();
        requireThreadAccess(me, companyId, candidateId);
        String senderTypeToMarkRead = Objects.equals(me.getId(), candidateId)
                ? SENDER_BAKERY_STAFF
                : SENDER_CANDIDATE;
        chatRepo.markThreadAsRead(companyId, candidateId, senderTypeToMarkRead);
        return chatRepo.findByCompanyIdAndCandidateIdOrderByCreatedAtAsc(companyId, candidateId);
    }

    @Transactional
    public long markThreadAsRead(Long companyId, Long candidateId) {
        User me = accessService.currentUser();
        requireThreadAccess(me, companyId, candidateId);
        String senderTypeToMarkRead = Objects.equals(me.getId(), candidateId)
                ? SENDER_BAKERY_STAFF
                : SENDER_CANDIDATE;
        chatRepo.markThreadAsRead(companyId, candidateId, senderTypeToMarkRead);
        return countTotalUnreadForUser(me);
    }

    @Transactional
    public List<WebChatMessage> getConversation(Long partnerId) {
        User me = accessService.currentUser();
        // Tương thích ngược: suy ra thread từ vai trò hiện tại của me
        if (isActiveStaffRole(me) && me.getCompany() != null) {
            return getThread(me.getCompany().getId(), partnerId);
        }
        User partner = userRepo.findById(partnerId).orElse(null);
        if (partner != null && isActiveStaffRole(partner) && partner.getCompany() != null) {
            return getThread(partner.getCompany().getId(), me.getId());
        }
        if (accessService.isAdmin(me)) {
            List<WebChatMessage> byCandidate = chatRepo.findByCandidateIdOrderByCreatedAtDesc(partnerId);
            if (!byCandidate.isEmpty() && byCandidate.get(0).getCompanyId() != null) {
                return getThread(byCandidate.get(0).getCompanyId(), partnerId);
            }
        }
        chatRepo.markMessagesAsRead(me.getId(), partnerId);
        return chatRepo.findConversation(me.getId(), partnerId);
    }

    @Transactional
    public long markConversationAsRead(Long partnerId) {
        User me = accessService.currentUser();
        if (isActiveStaffRole(me) && me.getCompany() != null) {
            return markThreadAsRead(me.getCompany().getId(), partnerId);
        }
        User partner = userRepo.findById(partnerId).orElse(null);
        if (partner != null && isActiveStaffRole(partner) && partner.getCompany() != null) {
            return markThreadAsRead(partner.getCompany().getId(), me.getId());
        }
        chatRepo.markMessagesAsRead(me.getId(), partnerId);
        return countTotalUnreadForUser(me);
    }

    @Transactional
    public WebChatMessage sendMessage(SendChatRequest req) {
        User me = accessService.currentUser();
        if (req.content() == null || req.content().trim().isEmpty()) {
            throw new IllegalArgumentException("Nội dung tin nhắn không được để trống");
        }

        Job job = req.jobId() != null ? jobRepo.findById(req.jobId()).orElse(null) : null;
        Long companyId = req.companyId();
        Long candidateId = req.candidateId();
        String senderType;

        if (companyId != null && candidateId != null) {
            // Chế độ Shared Inbox chuẩn: gửi thẳng vào cặp (companyId, candidateId)
            if (!companyRepo.existsById(companyId)) {
                throw new IllegalArgumentException("Không tìm thấy tiệm bánh");
            }
            if (Objects.equals(me.getId(), candidateId)) {
                if (isActiveBakeryStaff(me, companyId)) {
                    throw new IllegalArgumentException("Bạn đang là nhân sự của tiệm bánh này");
                }
                senderType = SENDER_CANDIDATE;
            } else if (isActiveBakeryStaff(me, companyId) || accessService.isAdmin(me)) {
                senderType = SENDER_BAKERY_STAFF;
            } else {
                throw new AccessDeniedException("Bạn không có quyền gửi tin vào hộp thư của tiệm bánh này");
            }
        } else {
            // Tương thích ngược nếu caller gửi receiverId cũ
            if (req.receiverId() == null) {
                throw new IllegalArgumentException("Thiếu thông tin hộp thư hoặc người nhận tin nhắn");
            }
            if (Objects.equals(me.getId(), req.receiverId())) {
                throw new IllegalArgumentException("Không thể tự gửi tin nhắn cho chính mình");
            }
            User receiver = userRepo.findById(req.receiverId())
                    .orElseThrow(() -> new IllegalArgumentException("Không tìm thấy người nhận"));

            Company resolvedCompany = null;
            if (job != null && job.getCompany() != null) {
                resolvedCompany = job.getCompany();
            } else if (isActiveStaffRole(me) && me.getCompany() != null) {
                resolvedCompany = me.getCompany();
            } else if (isActiveStaffRole(receiver) && receiver.getCompany() != null) {
                resolvedCompany = receiver.getCompany();
            }
            if (resolvedCompany == null) {
                throw new IllegalArgumentException("Không xác định được hộp thư tiệm bánh");
            }
            companyId = resolvedCompany.getId();
            if (isActiveBakeryStaff(me, companyId) || accessService.isAdmin(me)) {
                candidateId = receiver.getId();
                senderType = SENDER_BAKERY_STAFF;
            } else {
                candidateId = me.getId();
                senderType = SENDER_CANDIDATE;
            }
        }

        Company company = companyRepo.findById(companyId)
                .orElseThrow(() -> new IllegalArgumentException("Không tìm thấy tiệm bánh"));
        User candidate = userRepo.findById(candidateId)
                .orElseThrow(() -> new IllegalArgumentException("Không tìm thấy ứng viên"));
        User repHr = findPrimaryActiveHr(company, candidate);

        WebChatMessage msg = new WebChatMessage();
        msg.setCompanyId(company.getId());
        msg.setCompanyName(company.getName() != null ? company.getName() : "Tiệm bánh");
        msg.setCandidateId(candidate.getId());
        msg.setSenderType(senderType);

        msg.setSenderId(me.getId());
        msg.setSenderName(me.getName() != null ? me.getName() : me.getEmail());
        msg.setSenderEmail(me.getEmail());

        if (SENDER_CANDIDATE.equals(senderType)) {
            if (repHr != null) {
                msg.setReceiverId(repHr.getId());
                msg.setReceiverName(repHr.getName() != null ? repHr.getName() : repHr.getEmail());
                msg.setReceiverEmail(repHr.getEmail());
            } else {
                msg.setReceiverId(company.getId());
                msg.setReceiverName(company.getName());
                msg.setReceiverEmail("Hộp thư tuyển dụng");
            }
        } else {
            msg.setReceiverId(candidate.getId());
            msg.setReceiverName(candidate.getName() != null ? candidate.getName() : candidate.getEmail());
            msg.setReceiverEmail(candidate.getEmail());
        }

        msg.setContent(req.content().trim());
        if (job != null) {
            msg.setJobId(job.getId());
            msg.setJobName(job.getName());
        }

        WebChatMessage saved = chatRepo.saveAndFlush(msg);

        // Fanout WebSocket STOMP tới ứng viên + TẤT CẢ HR đang hoạt động của tiệm (HR1, HR2...).
        // HR đã bị giáng chức hoặc rời tiệm sẽ KHÔNG nằm trong danh sách này -> mất luồng live ngay lập tức!
        Set<Long> recipients = new LinkedHashSet<>();
        recipients.add(candidate.getId());
        List<User> activeStaff = findActiveStaffUsers(company);
        if (!activeStaff.isEmpty()) {
            for (User staff : activeStaff) {
                recipients.add(staff.getId());
            }
        } else {
            for (User admin : findActiveSuperAdmins()) {
                recipients.add(admin.getId());
            }
        }
        recipients.add(me.getId());

        Runnable publishStomp = () -> {
            for (Long uid : recipients) {
                messagingTemplate.convertAndSend("/topic/web-chat/" + uid, saved);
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
        Company company = job.getCompany();
        if (company == null) {
            throw new IllegalArgumentException("Tin tuyển dụng chưa gắn thông tin tiệm bánh.");
        }

        // Chỉ chặn nếu người bấm CHÍNH LÀ nhân sự đang hoạt động của chính tiệm bánh đó
        if (isActiveBakeryStaff(me, company.getId())) {
            throw new IllegalArgumentException("Bạn đang là nhân sự phụ trách tin tuyển dụng này. Hãy mở biểu tượng Tin nhắn trên thanh tiêu đề để trao đổi với ứng viên.");
        }

        // Ưu tiên HR tạo tin nếu vẫn đang active staff của đúng tiệm, nếu không lấy HR active khác theo ID tăng dần
        User repHr = findPrimaryActiveHr(company, me, job);
        if (repHr == null) {
            repHr = findActiveSuperAdmins().stream()
                    .filter(u -> !Objects.equals(u.getId(), me.getId()))
                    .findFirst()
                    .orElse(null);
        }

        return new ContactSummary(
                repHr != null ? repHr.getId() : company.getId(),
                company.getId(),
                me.getId(),
                company.getName() != null ? company.getName() : "Tiệm bánh",
                repHr != null ? repHr.getEmail() : "Hộp thư tuyển dụng",
                "BAKERY_INBOX",
                company.getName() != null ? company.getName() : "Tiệm bánh",
                "Trao đổi về vị trí: " + job.getName(),
                null,
                0L
        );
    }

    @Transactional(readOnly = true)
    public long countTotalUnread() {
        User me = accessService.currentUser();
        return countTotalUnreadForUser(me);
    }

    private long countTotalUnreadForUser(User me) {
        if (me.getCompany() != null && isActiveStaffRole(me)) {
            return chatRepo.countUnreadForCompany(me.getCompany().getId());
        }
        if (accessService.isAdmin(me)) {
            return chatRepo.countAllUnreadFromCandidates();
        }
        return chatRepo.countUnreadForCandidate(me.getId());
    }

    private void requireThreadAccess(User me, Long companyId, Long candidateId) {
        if (companyId == null || candidateId == null) {
            throw new IllegalArgumentException("Thiếu companyId hoặc candidateId của hội thoại");
        }
        boolean allowed = Objects.equals(me.getId(), candidateId)
                || isActiveBakeryStaff(me, companyId)
                || accessService.isAdmin(me);
        if (!allowed) {
            throw new AccessDeniedException("Bạn không có quyền truy cập hộp thư này");
        }
    }

    private List<User> findActiveStaffUsers(Company company) {
        if (company == null || company.getId() == null) return List.of();
        return userRepo.findByCompany(company).stream()
                .filter(u -> isActiveBakeryStaff(u, company.getId()))
                .sorted(Comparator.comparing(User::getId))
                .toList();
    }

    private List<User> findActiveSuperAdmins() {
        return userRepo.findAll().stream()
                .filter(this::isSuperAdmin)
                .sorted(Comparator.comparing(User::getId))
                .toList();
    }

    private User findPrimaryActiveHr(Company company, User requester) {
        return findPrimaryActiveHr(company, requester, null);
    }

    private User findPrimaryActiveHr(Company company, User requester, Job job) {
        Long requesterId = requester != null ? requester.getId() : null;
        if (company == null || company.getId() == null) return null;

        // Ưu tiên 1: Người tạo tin nếu vẫn là active staff của ĐÚNG tiệm bánh đó
        if (job != null && job.getCreatedBy() != null && !job.getCreatedBy().isBlank()) {
            User creator = userRepo.findByEmail(job.getCreatedBy());
            if (creator != null
                    && !Objects.equals(creator.getId(), requesterId)
                    && isActiveBakeryStaff(creator, company.getId())) {
                return creator;
            }
        }

        // Ưu tiên 2: HR active khác của đúng tiệm (sắp xếp ID tăng dần để ổn định)
        return findActiveStaffUsers(company).stream()
                .filter(u -> !Objects.equals(u.getId(), requesterId))
                .findFirst()
                .orElse(null);
    }

    private boolean isActiveBakeryStaff(User u, Long companyId) {
        return isActiveStaffRole(u)
                && companyId != null
                && u.getCompany() != null
                && Objects.equals(u.getCompany().getId(), companyId);
    }

    private boolean isActiveStaffRole(User u) {
        return u != null && u.getRole() != null && u.getRole().isActive()
                && !"USER".equalsIgnoreCase(u.getRole().getName());
    }

    private boolean isSuperAdmin(User u) {
        return u != null && u.getRole() != null && u.getRole().isActive()
                && "SUPER_ADMIN".equalsIgnoreCase(u.getRole().getName());
    }
}
