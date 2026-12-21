package vn.hoidanit.jobhunter.service;

import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import vn.hoidanit.jobhunter.domain.Company;
import vn.hoidanit.jobhunter.domain.EmploymentHistory;
import vn.hoidanit.jobhunter.domain.Job;
import vn.hoidanit.jobhunter.domain.Resume;
import vn.hoidanit.jobhunter.domain.Role;
import vn.hoidanit.jobhunter.domain.User;
import vn.hoidanit.jobhunter.domain.WorkShift;
import vn.hoidanit.jobhunter.domain.response.employment.ResEmploymentHistoryDTO;
import vn.hoidanit.jobhunter.repository.EmploymentHistoryRepository;
import vn.hoidanit.jobhunter.repository.ResumeRepository;
import vn.hoidanit.jobhunter.repository.RoleRepository;
import vn.hoidanit.jobhunter.repository.UserRepository;
import vn.hoidanit.jobhunter.repository.WorkShiftRepository;
import vn.hoidanit.jobhunter.util.constant.EmploymentEndReasonEnum;
import vn.hoidanit.jobhunter.util.constant.EmploymentStatusEnum;
import vn.hoidanit.jobhunter.util.constant.ResumeStateEnum;
import vn.hoidanit.jobhunter.util.constant.WorkShiftStatusEnum;
import vn.hoidanit.jobhunter.util.error.IdInvalidException;

import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

@Service
public class EmploymentService {
    private static final ZoneId VN_ZONE = ZoneId.of("Asia/Ho_Chi_Minh");
    private static final DateTimeFormatter DATE_FMT = DateTimeFormatter.ofPattern("dd/MM/yyyy");
    private static final Set<WorkShiftStatusEnum> CANCELLABLE_SHIFT_STATUSES =
            EnumSet.of(WorkShiftStatusEnum.ASSIGNED, WorkShiftStatusEnum.CONFIRMED);

    private final EmploymentHistoryRepository historyRepository;
    private final WorkShiftRepository workShiftRepository;
    private final UserRepository userRepository;
    private final RoleRepository roleRepository;
    private final ResumeRepository resumeRepository;
    private final NotificationService notificationService;
    private final EmailService emailService;
    private final SimpMessagingTemplate messagingTemplate;

    public EmploymentService(EmploymentHistoryRepository historyRepository,
                             WorkShiftRepository workShiftRepository,
                             UserRepository userRepository,
                             RoleRepository roleRepository,
                             ResumeRepository resumeRepository,
                             NotificationService notificationService,
                             EmailService emailService,
                             SimpMessagingTemplate messagingTemplate) {
        this.historyRepository = historyRepository;
        this.workShiftRepository = workShiftRepository;
        this.userRepository = userRepository;
        this.roleRepository = roleRepository;
        this.resumeRepository = resumeRepository;
        this.notificationService = notificationService;
        this.emailService = emailService;
        this.messagingTemplate = messagingTemplate;
    }

    public List<ResEmploymentHistoryDTO> getHistoryForUser(User user) {
        return historyRepository.findByUserOrderByStartDateDescIdDesc(user)
                .stream()
                .map(this::toDTO)
                .collect(Collectors.toList());
    }

    public List<WorkShift> findUpcomingShifts(User user, Company company) {
        if (user == null || company == null) return List.of();
        ZonedDateTime nowVn = ZonedDateTime.now(VN_ZONE);
        LocalDate today = nowVn.toLocalDate();
        LocalTime nowTime = nowVn.toLocalTime();

        return workShiftRepository
                .findByUserAndCompanyAndStatusInAndShiftDateGreaterThanEqualOrderByShiftDateAscStartTimeAsc(
                        user, company, CANCELLABLE_SHIFT_STATUSES, today)
                .stream()
                .filter(shift -> isNotYetStarted(shift, today, nowTime))
                .collect(Collectors.toList());
    }

    public int countUpcomingShifts(User user, Company company) {
        return findUpcomingShifts(user, company).size();
    }

    private boolean isNotYetStarted(WorkShift shift, LocalDate today, LocalTime nowTime) {
        if (shift.getShiftDate() == null) return false;
        if (shift.getShiftDate().isAfter(today)) return true;
        if (!shift.getShiftDate().isEqual(today)) return false;
        String start = shift.getStartTime();
        if (start == null || start.isBlank()) return false;
        try {
            return LocalTime.parse(start.trim()).isAfter(nowTime);
        } catch (Exception ignored) {
            return false;
        }
    }

    @Transactional
    public void openActiveHistory(User user, Company company, Job job, String note) {
        if (user == null || company == null) return;
        Optional<EmploymentHistory> existing = historyRepository
                .findFirstByUserAndCompanyAndStatusOrderByStartDateDescIdDesc(
                        user, company, EmploymentStatusEnum.ACTIVE);
        if (existing.isPresent()) {
            EmploymentHistory active = existing.get();
            if (active.getJob() == null && job != null) {
                active.setJob(job);
                historyRepository.save(active);
            }
            return;
        }
        EmploymentHistory history = new EmploymentHistory();
        history.setUser(user);
        history.setCompany(company);
        history.setJob(job);
        history.setStartDate(LocalDate.now(VN_ZONE));
        history.setStatus(EmploymentStatusEnum.ACTIVE);
        history.setNote(note);
        historyRepository.save(history);
    }

    @Transactional
    public void closeActiveHistory(User user, Company company, EmploymentEndReasonEnum reason, String note) {
        if (user == null || company == null) return;
        LocalDate today = LocalDate.now(VN_ZONE);
        Optional<EmploymentHistory> opt = historyRepository
                .findFirstByUserAndCompanyAndStatusOrderByStartDateDescIdDesc(
                        user, company, EmploymentStatusEnum.ACTIVE);
        EmploymentHistory history;
        if (opt.isPresent()) {
            history = opt.get();
        } else {
            history = new EmploymentHistory();
            history.setUser(user);
            history.setCompany(company);
            LocalDate fallbackStart = user.getCreatedAt() != null
                    ? user.getCreatedAt().atZone(VN_ZONE).toLocalDate()
                    : today;
            history.setStartDate(fallbackStart.isAfter(today) ? today : fallbackStart);
        }
        history.setEndDate(today);
        history.setStatus(EmploymentStatusEnum.ENDED);
        history.setEndReason(reason);
        if (note != null && !note.isBlank()) {
            String trimmed = note.trim();
            String existingNote = history.getNote();
            history.setNote((existingNote == null || existingNote.isBlank())
                    ? trimmed
                    : existingNote + " | " + trimmed);
        }
        historyRepository.save(history);
    }

    @Transactional
    public int cancelUpcomingShifts(User user, Company company, String reasonLabel) {
        List<WorkShift> upcoming = findUpcomingShifts(user, company);
        if (upcoming.isEmpty()) return 0;
        String dateStr = LocalDate.now(VN_ZONE).format(DATE_FMT);
        String systemNote = "[Hệ thống] " + reasonLabel + " ngày " + dateStr;
        for (WorkShift shift : upcoming) {
            shift.setStatus(WorkShiftStatusEnum.CANCELLED);
            String oldNote = shift.getNote();
            shift.setNote((oldNote == null || oldNote.isBlank()) ? systemNote : oldNote + " | " + systemNote);
        }
        workShiftRepository.saveAll(upcoming);
        messagingTemplate.convertAndSend("/topic/shifts", "REFRESH");
        if (user.getId() != null) {
            messagingTemplate.convertAndSend("/topic/shifts/" + user.getId(), "REFRESH");
        }
        return upcoming.size();
    }

    @Transactional
    public void demoteCompanyRoleIfNeeded(User user) {
        if (user == null || user.getRole() == null) return;
        String roleName = user.getRole().getName();
        if ("SUPER_ADMIN".equals(roleName) || "USER".equals(roleName)) return;
        Role userRole = roleRepository.findByName("USER");
        if (userRole != null) {
            user.setRole(userRole);
        }
    }

    private void notifyCompanyHrs(Company company, Long excludedUserId, ResumeStateEnum status,
                                  String title, String body, Resume resume) {
        if (company == null) return;
        List<User> staff = userRepository.findByCompany(company);
        for (User member : staff) {
            if (member.getId() == null || member.getId().equals(excludedUserId)) continue;
            Role role = member.getRole();
            if (role == null || !role.isActive() || "USER".equals(role.getName())) continue;
            notificationService.createSystemNotification(member, status, title, body, resume);
        }
    }

    @Transactional
    public Map<String, Object> resign(User user, String note) throws IdInvalidException {
        Company oldCompany = user.getCompany();
        if (oldCompany == null) {
            throw new IdInvalidException("Bạn hiện chưa thuộc tiệm bánh nào.");
        }
        String oldCompanyName = oldCompany.getName() != null ? oldCompany.getName() : "tiệm bánh";
        int cancelledShifts = cancelUpcomingShifts(user, oldCompany, "Nhân viên đã nghỉ việc");
        closeActiveHistory(user, oldCompany, EmploymentEndReasonEnum.RESIGNED,
                (note != null && !note.isBlank()) ? "Lý do nghỉ: " + note.trim() : "Nhân viên chủ động nghỉ việc");
        demoteCompanyRoleIfNeeded(user);
        user.setCompany(null);
        userRepository.save(user);

        String body = "Nhân viên " + user.getName() + " (" + user.getEmail() + ") đã nghỉ việc tại "
                + oldCompanyName + "."
                + (cancelledShifts > 0 ? " Có " + cancelledShifts + " ca làm sắp tới đã chuyển sang trạng thái ĐÃ HỦY để tiệm sắp xếp người thay thế." : "")
                + ((note != null && !note.isBlank()) ? " Lý do: " + note.trim() : "");
        notifyCompanyHrs(oldCompany, user.getId(), ResumeStateEnum.REJECTED,
                "Nhân viên đã nghỉ việc", body, null);

        messagingTemplate.convertAndSend("/topic/users/" + user.getId(), "REFRESH");
        messagingTemplate.convertAndSend("/topic/shifts", "REFRESH");

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("previousCompanyName", oldCompanyName);
        result.put("cancelledShifts", cancelledShifts);
        return result;
    }

    @Transactional
    public Map<String, Object> acceptOffer(User user, long resumeId) throws IdInvalidException {
        Resume resume = resumeRepository.findById(resumeId)
                .orElseThrow(() -> new IdInvalidException("Không tìm thấy hồ sơ ứng tuyển."));
        if (resume.getUser() == null || !resume.getUser().getId().equals(user.getId())) {
            throw new IdInvalidException("Bạn không có quyền thao tác trên hồ sơ này.");
        }
        if (resume.getStatus() != ResumeStateEnum.OFFERED) {
            throw new IdInvalidException("Hồ sơ này hiện không ở trạng thái OFFERED.");
        }
        if (resume.getJob() == null || resume.getJob().getCompany() == null) {
            throw new IdInvalidException("Thông tin tiệm bánh của Offer không hợp lệ.");
        }

        Company oldCompany = user.getCompany();
        Company newCompany = resume.getJob().getCompany();
        String newCompanyName = newCompany.getName() != null ? newCompany.getName() : "tiệm bánh mới";
        String oldCompanyName = null;
        int cancelledShifts = 0;

        if (oldCompany != null && !oldCompany.getId().equals(newCompany.getId())) {
            oldCompanyName = oldCompany.getName() != null ? oldCompany.getName() : "tiệm bánh cũ";
            cancelledShifts = cancelUpcomingShifts(user, oldCompany,
                    "Nhân viên đã chuyển sang " + newCompanyName);
            closeActiveHistory(user, oldCompany, EmploymentEndReasonEnum.SWITCHED_COMPANY,
                    "Chuyển sang làm việc tại " + newCompanyName);
            demoteCompanyRoleIfNeeded(user);

            String leaveBody = "Nhân viên " + user.getName() + " (" + user.getEmail() + ") đã chấp nhận Offer và chuyển sang "
                    + newCompanyName + "."
                    + (cancelledShifts > 0 ? " Có " + cancelledShifts + " ca sắp tới đã chuyển sang trạng thái ĐÃ HỦY để tiệm xếp người thay thế." : "");
            notifyCompanyHrs(oldCompany, user.getId(), ResumeStateEnum.REJECTED,
                    "Nhân viên chuyển sang tiệm khác", leaveBody, null);
        }

        user.setCompany(newCompany);
        userRepository.save(user);
        openActiveHistory(user, newCompany, resume.getJob(),
                oldCompanyName != null
                        ? "Chấp nhận Offer và chuyển từ " + oldCompanyName
                        : "Chấp nhận Offer nhận việc chính thức");

        resume.setStatus(ResumeStateEnum.APPROVED);
        resume.setInterviewDate(null);
        resume.setInterviewTime(null);
        resume.setMeetLink(null);
        resume.setInterviewType(null);
        resume.setNote(null);
        resumeRepository.save(resume);

        // Auto-decline any other pending offers so candidate cannot accept two bakeries
        List<Resume> otherOffers = resumeRepository.findByUserIdAndStatus(user.getId(), ResumeStateEnum.OFFERED);
        for (Resume other : otherOffers) {
            if (other.getId().equals(resume.getId())) continue;
            other.setStatus(ResumeStateEnum.REJECTED);
            other.setInterviewDate(null);
            other.setInterviewTime(null);
            other.setMeetLink(null);
            other.setInterviewType(null);
            other.setNote("Tự động từ chối vì ứng viên đã chấp nhận Offer khác tại " + newCompanyName);
            resumeRepository.save(other);
            if (other.getJob() != null && other.getJob().getCompany() != null
                    && !other.getJob().getCompany().getId().equals(newCompany.getId())) {
                notifyCompanyHrs(other.getJob().getCompany(), user.getId(), ResumeStateEnum.REJECTED,
                        "Ứng viên đã nhận Offer nơi khác",
                        user.getName() + " đã nhận Offer ở một tiệm bánh khác.", other);
            }
        }

        notificationService.createResumeNotification(resume);
        notifyCompanyHrs(newCompany, user.getId(), ResumeStateEnum.APPROVED,
                "Ứng viên đã chấp nhận Offer! 🎉",
                user.getName() + " (" + user.getEmail() + ") đã chấp nhận Offer vị trí "
                        + resume.getJob().getName() + " và trở thành nhân viên của tiệm.",
                resume);

        try {
            if (resume.getEmail() != null && !resume.getEmail().isBlank() && emailService != null) {
                emailService.sendApprovalEmail(resume.getEmail(), user.getName(),
                        newCompanyName, resume.getJob().getName());
            }
        } catch (Exception ex) {
            System.err.println(">>> [ACCEPT OFFER EMAIL ERROR] " + ex.getMessage());
        }

        messagingTemplate.convertAndSend("/topic/users/" + user.getId(), "REFRESH");
        messagingTemplate.convertAndSend("/topic/resumes", "REFRESH");
        messagingTemplate.convertAndSend("/topic/resumes/" + user.getId(), "REFRESH");
        messagingTemplate.convertAndSend("/topic/shifts", "REFRESH");

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("companyName", newCompanyName);
        result.put("previousCompanyName", oldCompanyName);
        result.put("cancelledShifts", cancelledShifts);
        return result;
    }

    @Transactional
    public void declineOffer(User user, long resumeId) throws IdInvalidException {
        Resume resume = resumeRepository.findById(resumeId)
                .orElseThrow(() -> new IdInvalidException("Không tìm thấy hồ sơ ứng tuyển."));
        if (resume.getUser() == null || !resume.getUser().getId().equals(user.getId())) {
            throw new IdInvalidException("Bạn không có quyền thao tác trên hồ sơ này.");
        }
        if (resume.getStatus() != ResumeStateEnum.OFFERED) {
            throw new IdInvalidException("Hồ sơ này hiện không ở trạng thái OFFERED.");
        }
        resume.setStatus(ResumeStateEnum.REJECTED);
        resume.setInterviewDate(null);
        resume.setInterviewTime(null);
        resume.setMeetLink(null);
        resume.setInterviewType(null);
        resume.setNote("Ứng viên đã từ chối Offer.");
        resumeRepository.save(resume);

        if (resume.getJob() != null && resume.getJob().getCompany() != null) {
            notifyCompanyHrs(resume.getJob().getCompany(), user.getId(), ResumeStateEnum.REJECTED,
                    "Ứng viên đã từ chối Offer",
                    user.getName() + " (" + user.getEmail() + ") đã từ chối Offer vị trí "
                            + resume.getJob().getName() + ".",
                    resume);
        }

        messagingTemplate.convertAndSend("/topic/resumes", "REFRESH");
        messagingTemplate.convertAndSend("/topic/resumes/" + user.getId(), "REFRESH");
    }

    private ResEmploymentHistoryDTO toDTO(EmploymentHistory h) {
        ResEmploymentHistoryDTO dto = new ResEmploymentHistoryDTO();
        dto.setId(h.getId());
        if (h.getCompany() != null) {
            dto.setCompanyId(h.getCompany().getId());
            dto.setCompanyName(h.getCompany().getName());
            dto.setCompanyLogo(h.getCompany().getLogo());
        }
        if (h.getJob() != null) {
            dto.setJobId(h.getJob().getId());
            dto.setJobName(h.getJob().getName());
        }
        dto.setStartDate(h.getStartDate());
        dto.setEndDate(h.getEndDate());
        dto.setStatus(h.getStatus());
        dto.setEndReason(h.getEndReason());
        dto.setNote(h.getNote());
        return dto;
    }
}
