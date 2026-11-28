package vn.hoidanit.jobhunter.service;

import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import vn.hoidanit.jobhunter.domain.Resume;
import vn.hoidanit.jobhunter.domain.User;
import vn.hoidanit.jobhunter.repository.ResumeRepository;

import java.util.Objects;

@Service
public class InterviewRoomAccess {
    public static final String PARTICIPANT_ROLE_HEADER = "jobcakeInterviewParticipantRole";

    public enum ParticipantRole { CANDIDATE, INTERVIEWER }

    private final ResumeRepository resumes;
    private final AccessService access;

    public InterviewRoomAccess(ResumeRepository resumes, AccessService access) {
        this.resumes = resumes;
        this.access = access;
    }

    public ParticipantRole requireParticipant(String roomId, User user) {
        if (!roomId.matches("resume-[1-9][0-9]{0,18}")) {
            throw denied();
        }
        long resumeId;
        try {
            resumeId = Long.parseLong(roomId.substring("resume-".length()));
        } catch (NumberFormatException ex) {
            throw denied();
        }
        return requireParticipant(resumes.findById(resumeId).orElseThrow(InterviewRoomAccess::denied), user);
    }

    public ParticipantRole requireParticipant(Resume resume, User user) {
        if ((resume.getUser() != null && Objects.equals(resume.getUser().getId(), user.getId()))
                || user.getEmail().equalsIgnoreCase(resume.getEmail())) {
            return ParticipantRole.CANDIDATE;
        }
        if (access.isAdmin(user)
                || (resume.getJob() != null && resume.getJob().getCompany() != null
                && user.getCompany() != null
                && Objects.equals(resume.getJob().getCompany().getId(), user.getCompany().getId())
                && access.hasPermission(user, "/api/v1/resumes", "PUT"))) {
            return ParticipantRole.INTERVIEWER;
        }
        throw denied();
    }

    private static AccessDeniedException denied() {
        return new AccessDeniedException("Bạn không có quyền tham gia phòng phỏng vấn của hồ sơ này");
    }
}
