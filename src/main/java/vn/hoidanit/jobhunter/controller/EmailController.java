package vn.hoidanit.jobhunter.controller;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import vn.hoidanit.jobhunter.domain.Resume;
import vn.hoidanit.jobhunter.domain.response.email.ResEmailInterview;
import vn.hoidanit.jobhunter.repository.ResumeRepository;
import vn.hoidanit.jobhunter.service.AccessService;
import vn.hoidanit.jobhunter.service.EmailService;
import vn.hoidanit.jobhunter.service.ResumeService;
import vn.hoidanit.jobhunter.service.SubscriberService;
import vn.hoidanit.jobhunter.util.annotation.ApiMessage;
import vn.hoidanit.jobhunter.util.constant.ResumeStateEnum;

@RestController
@RequestMapping("/api/v1")
public class EmailController {
    @Autowired
    private AccessService access;

    @Value("${app.frontend-url:https://jobhunter-fe-one.vercel.app}")
    private String frontendUrl;

    private final EmailService emailService;
    private final SubscriberService subscriberService;
    private final ResumeRepository resumeRepository;
    private final ResumeService resumeService;

    public EmailController(
            EmailService emailService,
            SubscriberService subscriberService,
            ResumeRepository resumeRepository,
            ResumeService resumeService
    ) {
        this.emailService = emailService;
        this.subscriberService = subscriberService;
        this.resumeRepository = resumeRepository;
        this.resumeService = resumeService;
    }

    @GetMapping("/email")
    @ApiMessage("send simple email")
    public String sendSimpleEmail() {
        subscriberService.sendSubscribersEmailJobs();
        return "ok";
    }

    @PostMapping({"/email/approve", "/email/schedule-interview"})
    public ResponseEntity<ResEmailInterview> sendApprovalEmail(@RequestBody ResEmailInterview reqInterview) {
        Resume resume = resumeRepository.findById(reqInterview.getResumeId())
                .orElseThrow(() -> new RuntimeException("Resume not found"));

        access.requireCompany(resume.getJob().getCompany());

        String normalizedType = "OFFLINE".equalsIgnoreCase(reqInterview.getInterviewType())
                ? "OFFLINE"
                : "ONLINE_P2P";

        resume.setStatus(ResumeStateEnum.REVIEWING);
        resume.setInterviewDate(reqInterview.getInterviewDate());
        resume.setInterviewTime(reqInterview.getInterviewTime());
        resume.setInterviewType(normalizedType);
        resume.setNote(reqInterview.getNote());
        reqInterview.setInterviewType(normalizedType);

        String candidateName = resume.getUser() != null ? resume.getUser().getName() : "Ứng viên";
        String companyName = resume.getJob() != null && resume.getJob().getCompany() != null
                ? resume.getJob().getCompany().getName() : "Tiệm Bánh";
        String jobTitle = resume.getJob() != null ? resume.getJob().getName() : "Vị trí ứng tuyển";

        if ("ONLINE_P2P".equals(normalizedType)) {
            // Tạo link Phòng Phỏng Vấn Trực Tuyến P2P (WebRTC) nội bộ của JobCake & gửi thư mời qua SMTP
            String baseUrl = (frontendUrl == null || frontendUrl.isBlank())
                    ? "https://jobhunter-fe-one.vercel.app"
                    : frontendUrl.replaceAll("/+$", "");
            String p2pRoomLink = baseUrl + "/interview/" + resume.getId();

            resume.setMeetLink(p2pRoomLink);
            reqInterview.setMeetLink(p2pRoomLink);

            emailService.sendOnlineP2pInterviewInvitationEmail(
                    resume.getEmail(),
                    candidateName,
                    companyName,
                    jobTitle,
                    reqInterview.getInterviewDate(),
                    reqInterview.getInterviewTime(),
                    p2pRoomLink,
                    reqInterview.getNote()
            );
        } else {
            // Phỏng vấn / Thử việc trực tiếp tại tiệm bánh
            resume.setMeetLink(null);
            reqInterview.setMeetLink(null);
            emailService.sendInterviewInvitationEmail(
                    resume.getJob().getCompany().getId().toString(),
                    resume.getEmail(),
                    candidateName,
                    companyName,
                    jobTitle,
                    reqInterview.getInterviewDate(),
                    reqInterview.getInterviewTime()
            );
        }

        resumeRepository.save(resume);
        resumeService.update(resume);

        return ResponseEntity.ok().body(reqInterview);
    }
}
