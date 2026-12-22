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
 * Hộp thư tuyển dụng chung theo tiệm bánh (Shared Inbox: cặp companyId + candidateId).
 * Mọi HR đang hoạt động của tiệm đều cùng đọc & trả lời; HR rời tiệm hoặc bị giáng chức mất quyền ngay lập tức.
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

    @Transactional(readOnly = true)
    public List<ContactSummary> getContactsForCurrentUser() {
        User me = accessService.currentUser();
        List<ContactSummary> contacts = new ArrayList<>();

        if (me.getCompany() != null && isActiveStaffRole(me)) {
            contacts = buildCompanyContacts(me);
        } else if (accessService.isAdmin(me)) {
            contacts = buildAdminContacts();
        } else {
            contacts = buildCandidateContacts(me);
        }

        contacts.sort(Comparator.comparing(ContactSummary::lastMessageAt, Comparator.nullsLast(Comparator.reverseOrder())));
        return contacts;
    }

    private List<ContactSummary> buildCompanyContacts(User me) {
        Long companyId = me.getCompany().getId();
        String companyName = safeName(me.getCompany().getName(), "Tiệm bánh");

        Map<Long, WebChatMessage> latest = new LinkedHashMap<>();
        Map<Long, Long> unread = new HashMap<>();
        for (WebChatMessage msg : chatRepo.findByCompanyIdOrderByCreatedAtDesc(companyId)) {
            Long candId = msg.getCandidateId();
            if (candId == null || Objects.equals(candId, me.getId())) continue;
            latest.putIfAbsent(candId, msg);
            if (SENDER_CANDIDATE.equals(msg.getSenderType()) && !msg.isRead()) {
                unread.merge(candId, 1L, Long::sum);
            }
        }
        // Gợi ý các ứng viên đã nộp CV vào tiệm của mình
        for (Resume r : resumeRepo.findAll()) {
            if (r.getJob() != null && r.getJob().getCompany() != null
                    && Objects.equals(r.getJob().getCompany().getId(), companyId)
                    && r.getUser() != null && !Objects.equals(r.getUser().getId(), me.getId())) {
                latest.putIfAbsent(r.getUser().getId(), null);
            }
        }

        List<ContactSummary> out = new ArrayList<>();
        for (var e : latest.entrySet()) {
            User cand = userRepo.findById(e.getKey()).orElse(null);
            if (cand == null) continue;
            WebChatMessage last = e.getValue();
            String preview = last == null ? "Bắt đầu cuộc trò chuyện..."
                    : (SENDER_BAKERY_STAFF.equals(last.getSenderType()) ? last.getSenderName() + ": " : "") + last.getContent();
            out.add(new ContactSummary(cand.getId(), companyId, cand.getId(),
                    safeName(cand.getName(), cand.getEmail()), cand.getEmail(), "USER", companyName,
                    preview, last != null ? last.getCreatedAt() : null, unread.getOrDefault(cand.getId(), 0L)));
        }
        return out;
    }

    private List<ContactSummary> buildAdminContacts() {
        Map<String, WebChatMessage> latest = new LinkedHashMap<>();
        Map<String, Long> unread = new HashMap<>();
        for (WebChatMessage msg : chatRepo.findByCompanyIdIsNotNullOrderByCreatedAtDesc()) {
            if (msg.getCompanyId() == null || msg.getCandidateId() == null) continue;
            String key = msg.getCompanyId() + ":" + msg.getCandidateId();
            latest.putIfAbsent(key, msg);
            if (SENDER_CANDIDATE.equals(msg.getSenderType()) && !msg.isRead()) {
                unread.merge(key, 1L, Long::sum);
            }
        }

        List<ContactSummary> out = new ArrayList<>();
        for (var e : latest.entrySet()) {
            WebChatMessage last = e.getValue();
            User cand = userRepo.findById(last.getCandidateId()).orElse(null);
            Company company = companyRepo.findById(last.getCompanyId()).orElse(null);
            if (cand == null || company == null) continue;
            out.add(new ContactSummary(cand.getId(), company.getId(), cand.getId(),
                    safeName(cand.getName(), cand.getEmail()), cand.getEmail(), "USER",
                    safeName(company.getName(), "Tiệm bánh"), last.getContent(), last.getCreatedAt(),
                    unread.getOrDefault(e.getKey(), 0L)));
        }
        return out;
    }

    private List<ContactSummary> buildCandidateContacts(User me) {
        Map<Long, WebChatMessage> latest = new LinkedHashMap<>();
        Map<Long, Long> unread = new HashMap<>();
        for (WebChatMessage msg : chatRepo.findByCandidateIdOrderByCreatedAtDesc(me.getId())) {
            if (msg.getCompanyId() == null) continue;
            latest.putIfAbsent(msg.getCompanyId(), msg);
            if (SENDER_BAKERY_STAFF.equals(msg.getSenderType()) && !msg.isRead()) {
                unread.merge(msg.getCompanyId(), 1L, Long::sum);
            }
        }
        for (Resume r : resumeRepo.findByUserId(me.getId())) {
            if (r.getJob() != null && r.getJob().getCompany() != null) {
                latest.putIfAbsent(r.getJob().getCompany().getId(), null);
            }
        }

        List<ContactSummary> out = new ArrayList<>();
        for (var e : latest.entrySet()) {
            Company company = companyRepo.findById(e.getKey()).orElse(null);
            if (company == null) continue;
            User repHr = findPrimaryActiveHr(company, me, null);
            WebChatMessage last = e.getValue();
            String preview = last == null ? "Bắt đầu cuộc trò chuyện với tiệm bánh..."
                    : (SENDER_BAKERY_STAFF.equals(last.getSenderType()) ? last.getSenderName() + ": " : "Bạn: ") + last.getContent();
            String companyName = safeName(company.getName(), "Tiệm bánh");
            out.add(new ContactSummary(repHr != null ? repHr.getId() : company.getId(), company.getId(), me.getId(),
                    companyName, repHr != null ? repHr.getEmail() : "Hộp thư tuyển dụng", "BAKERY_INBOX",
                    companyName, preview, last != null ? last.getCreatedAt() : null, unread.getOrDefault(company.getId(), 0L)));
        }
        return out;
    }

    @Transactional
    public List<WebChatMessage> getThread(Long companyId, Long candidateId) {
        User me = accessService.currentUser();
        requireThreadAccess(me, companyId, candidateId);
        chatRepo.markThreadAsRead(companyId, candidateId, oppositeSenderType(me, candidateId));
        return chatRepo.findByCompanyIdAndCandidateIdOrderByCreatedAtAsc(companyId, candidateId);
    }

    @Transactional
    public long markThreadAsRead(Long companyId, Long candidateId) {
        User me = accessService.currentUser();
        requireThreadAccess(me, companyId, candidateId);
        chatRepo.markThreadAsRead(companyId, candidateId, oppositeSenderType(me, candidateId));
        return countUnreadFor(me);
    }

    @Transactional
    public WebChatMessage sendMessage(SendChatRequest req) {
        User me = accessService.currentUser();
        if (req.companyId() == null || req.candidateId() == null) {
            throw new IllegalArgumentException("Thiếu companyId hoặc candidateId của hộp thư");
        }
        if (req.content() == null || req.content().trim().isEmpty()) {
            throw new IllegalArgumentException("Nội dung tin nhắn không được để trống");
        }

        Company company = companyRepo.findById(req.companyId())
                .orElseThrow(() -> new IllegalArgumentException("Không tìm thấy tiệm bánh"));
        User candidate = userRepo.findById(req.candidateId())
                .orElseThrow(() -> new IllegalArgumentException("Không tìm thấy ứng viên"));

        String senderType;
        if (Objects.equals(me.getId(), candidate.getId())) {
            if (isActiveBakeryStaff(me, company.getId())) {
                throw new IllegalArgumentException("Bạn đang là nhân sự của tiệm bánh này");
            }
            senderType = SENDER_CANDIDATE;
        } else if (isActiveBakeryStaff(me, company.getId()) || accessService.isAdmin(me)) {
            senderType = SENDER_BAKERY_STAFF;
        } else {
            throw new AccessDeniedException("Bạn không có quyền gửi tin vào hộp thư của tiệm bánh này");
        }

        WebChatMessage msg = new WebChatMessage();
        msg.setCompanyId(company.getId());
        msg.setCompanyName(safeName(company.getName(), "Tiệm bánh"));
        msg.setCandidateId(candidate.getId());
        msg.setSenderType(senderType);
        msg.setSenderId(me.getId());
        msg.setSenderName(safeName(me.getName(), me.getEmail()));
        msg.setSenderEmail(me.getEmail());
        msg.setContent(req.content().trim());

        if (SENDER_CANDIDATE.equals(senderType)) {
            User repHr = findPrimaryActiveHr(company, candidate, null);
            msg.setReceiverId(repHr != null ? repHr.getId() : company.getId());
            msg.setReceiverName(repHr != null ? safeName(repHr.getName(), repHr.getEmail()) : company.getName());
            msg.setReceiverEmail(repHr != null ? repHr.getEmail() : "Hộp thư tuyển dụng");
        } else {
            msg.setReceiverId(candidate.getId());
            msg.setReceiverName(safeName(candidate.getName(), candidate.getEmail()));
            msg.setReceiverEmail(candidate.getEmail());
        }

        if (req.jobId() != null) {
            jobRepo.findById(req.jobId()).ifPresent(job -> {
                msg.setJobId(job.getId());
                msg.setJobName(job.getName());
            });
        }

        WebChatMessage saved = chatRepo.saveAndFlush(msg);
        publishAfterCommit(company, candidate.getId(), me.getId(), saved);
        return saved;
    }

    private void publishAfterCommit(Company company, Long candidateId, Long senderId, WebChatMessage saved) {
        Set<Long> recipients = new LinkedHashSet<>();
        recipients.add(candidateId);
        List<User> activeStaff = findActiveStaffUsers(company);
        if (!activeStaff.isEmpty()) {
            activeStaff.forEach(s -> recipients.add(s.getId()));
        } else {
            findActiveSuperAdmins().forEach(a -> recipients.add(a.getId()));
        }
        recipients.add(senderId);

        Runnable send = () -> recipients.forEach(uid -> messagingTemplate.convertAndSend("/topic/web-chat/" + uid, saved));
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    send.run();
                }
            });
        } else {
            send.run();
        }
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
        if (isActiveBakeryStaff(me, company.getId())) {
            throw new IllegalArgumentException("Bạn đang là nhân sự phụ trách tin tuyển dụng này. Hãy mở biểu tượng Tin nhắn trên thanh tiêu đề để trao đổi với ứng viên.");
        }

        User repHr = findPrimaryActiveHr(company, me, job);
        if (repHr == null) {
            repHr = findActiveSuperAdmins().stream().filter(u -> !Objects.equals(u.getId(), me.getId())).findFirst().orElse(null);
        }
        String companyName = safeName(company.getName(), "Tiệm bánh");
        return new ContactSummary(repHr != null ? repHr.getId() : company.getId(), company.getId(), me.getId(),
                companyName, repHr != null ? repHr.getEmail() : "Hộp thư tuyển dụng", "BAKERY_INBOX",
                companyName, "Trao đổi về vị trí: " + job.getName(), null, 0L);
    }

    @Transactional(readOnly = true)
    public long countTotalUnread() {
        return countUnreadFor(accessService.currentUser());
    }

    private long countUnreadFor(User me) {
        if (me.getCompany() != null && isActiveStaffRole(me)) {
            return chatRepo.countUnreadForCompany(me.getCompany().getId());
        }
        return accessService.isAdmin(me)
                ? chatRepo.countAllUnreadFromCandidates()
                : chatRepo.countUnreadForCandidate(me.getId());
    }

    private String oppositeSenderType(User me, Long candidateId) {
        return Objects.equals(me.getId(), candidateId) ? SENDER_BAKERY_STAFF : SENDER_CANDIDATE;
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
        return userRepo.findByCompany(company).stream()
                .filter(u -> isActiveBakeryStaff(u, company.getId()))
                .sorted(Comparator.comparing(User::getId))
                .toList();
    }

    private List<User> findActiveSuperAdmins() {
        return userRepo.findAll().stream()
                .filter(u -> u.getRole() != null && u.getRole().isActive() && "SUPER_ADMIN".equalsIgnoreCase(u.getRole().getName()))
                .sorted(Comparator.comparing(User::getId))
                .toList();
    }

    private User findPrimaryActiveHr(Company company, User requester, Job job) {
        Long reqId = requester != null ? requester.getId() : null;
        if (job != null && job.getCreatedBy() != null && !job.getCreatedBy().isBlank()) {
            User creator = userRepo.findByEmail(job.getCreatedBy());
            if (creator != null && !Objects.equals(creator.getId(), reqId) && isActiveBakeryStaff(creator, company.getId())) {
                return creator;
            }
        }
        return findActiveStaffUsers(company).stream().filter(u -> !Objects.equals(u.getId(), reqId)).findFirst().orElse(null);
    }

    private boolean isActiveBakeryStaff(User u, Long companyId) {
        return isActiveStaffRole(u) && companyId != null && u.getCompany() != null && Objects.equals(u.getCompany().getId(), companyId);
    }

    private boolean isActiveStaffRole(User u) {
        return u != null && u.getRole() != null && u.getRole().isActive() && !"USER".equalsIgnoreCase(u.getRole().getName());
    }

    private String safeName(String name, String fallback) {
        return (name != null && !name.isBlank()) ? name : fallback;
    }
}
