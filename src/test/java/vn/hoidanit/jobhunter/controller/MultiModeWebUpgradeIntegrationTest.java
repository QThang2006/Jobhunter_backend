package vn.hoidanit.jobhunter.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.messaging.simp.SimpMessageHeaderAccessor;
import org.springframework.messaging.simp.SimpMessageType;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;
import vn.hoidanit.jobhunter.domain.*;
import vn.hoidanit.jobhunter.repository.*;
import vn.hoidanit.jobhunter.service.InterviewRoomAccess;
import vn.hoidanit.jobhunter.service.InterviewRoomAccess.ParticipantRole;
import vn.hoidanit.jobhunter.util.constant.LevelEnum;
import vn.hoidanit.jobhunter.util.constant.ResumeStateEnum;

import java.util.List;
import java.util.Map;

import static org.hamcrest.Matchers.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Transactional
class MultiModeWebUpgradeIntegrationTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private UserRepository userRepository;
    @Autowired private RoleRepository roleRepository;
    @Autowired private PermissionRepository permissionRepository;
    @Autowired private CompanyRepository companyRepository;
    @Autowired private SkillRepository skillRepository;
    @Autowired private JobRepository jobRepository;
    @Autowired private ResumeRepository resumeRepository;
    @Autowired private WebRtcSignalingController webRtcSignalingController;

    private SimpMessageHeaderAccessor signalHeaders(String sessionId, ParticipantRole role) {
        var headers = SimpMessageHeaderAccessor.create(SimpMessageType.MESSAGE);
        headers.setSessionId(sessionId);
        headers.setHeader(InterviewRoomAccess.PARTICIPANT_ROLE_HEADER, role);
        return headers;
    }

    private User adminUser;
    private User hrUser;
    private User candidateUser;
    private Job bakeryJob;
    private Resume candidateResume;

    @Autowired private jakarta.persistence.EntityManager entityManager;
    @org.springframework.boot.test.mock.mockito.MockBean private vn.hoidanit.jobhunter.service.EmailService emailService;

    @Test
    @WithMockUser(username = "hr.sweety@jobcake.vn")
    void approvalPreservesExistingEmployerAndInterview() throws Exception {
        Company currentEmployer = new Company();
        currentEmployer.setName("Tiệm hiện tại");
        currentEmployer = companyRepository.save(currentEmployer);
        candidateUser.setCompany(currentEmployer);
        candidateResume.setNote("Giữ lịch phỏng vấn");
        entityManager.flush();
        mockMvc.perform(put("/api/v1/resumes").contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("id", candidateResume.getId(), "status", "APPROVED"))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message", containsString("OFFERED")));
        entityManager.clear();
        var saved = resumeRepository.findById(candidateResume.getId()).orElseThrow();
        org.junit.jupiter.api.Assertions.assertEquals(ResumeStateEnum.REVIEWING, saved.getStatus());
        org.junit.jupiter.api.Assertions.assertEquals("Giữ lịch phỏng vấn", saved.getNote());
        org.junit.jupiter.api.Assertions.assertEquals(currentEmployer.getId(), saved.getUser().getCompany().getId());
        org.mockito.Mockito.verifyNoInteractions(emailService);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {false, true})
    @WithMockUser(username = "hr.sweety@jobcake.vn")
    void directApprovalIsBlocked_andOfferAcceptedAssignsCompany(boolean alreadyEmployed) throws Exception {
        var employer = bakeryJob.getCompany();
        if (alreadyEmployed) candidateUser.setCompany(employer);
        entityManager.flush();
        mockMvc.perform(put("/api/v1/resumes").contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("id", candidateResume.getId(), "status", "APPROVED"))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message", containsString("OFFERED")));
        mockMvc.perform(put("/api/v1/resumes").contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("id", candidateResume.getId(), "status", "OFFERED", "note", "Mức lương 12tr"))))
                .andExpect(status().isOk());
        mockMvc.perform(post("/api/v1/resumes/" + candidateResume.getId() + "/accept-offer")
                        .with(org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user(candidateUser.getEmail())))
                .andExpect(status().isOk());
        entityManager.flush();
        entityManager.clear();
        org.junit.jupiter.api.Assertions.assertEquals(employer.getId(), userRepository.findById(candidateUser.getId()).orElseThrow().getCompany().getId());
        org.junit.jupiter.api.Assertions.assertEquals(ResumeStateEnum.APPROVED, resumeRepository.findById(candidateResume.getId()).orElseThrow().getStatus());
    }

    @BeforeEach
    void setupTestData() {
        Role adminRole = roleRepository.findByName("SUPER_ADMIN");
        if (adminRole == null) {
            adminRole = new Role();
            adminRole.setName("SUPER_ADMIN");
            adminRole.setActive(true);
            adminRole = roleRepository.save(adminRole);
        }
        Permission getJobsPerm = new Permission("Get jobs", "/api/v1/jobs", "GET", "JOBS");
        getJobsPerm = permissionRepository.save(getJobsPerm);

        Role hrRole = new Role();
        hrRole.setName("HR_BAKERY");
        hrRole.setActive(true);
        Permission updateResumes = permissionRepository.save(new Permission("Duyệt hồ sơ", "/api/v1/resumes", "PUT", "RESUMES"));
        hrRole.setPermissions(List.of(getJobsPerm, updateResumes));
        hrRole = roleRepository.save(hrRole);

        Role userRole = roleRepository.findByName("USER");
        if (userRole == null) {
            userRole = new Role();
            userRole.setName("USER");
            userRole.setActive(true);
            userRole = roleRepository.save(userRole);
        }

        Company bakery = new Company();
        bakery.setName("Sweetybynhi Bakery");
        bakery.setAddress("Đà Nẵng");
        bakery = companyRepository.save(bakery);

        adminUser = new User();
        adminUser.setEmail("superadmin@jobcake.vn");
        adminUser.setName("Super Admin");
        adminUser.setPassword("hashed");
        adminUser.setRole(adminRole);
        adminUser = userRepository.save(adminUser);

        hrUser = new User();
        hrUser.setEmail("hr.sweety@jobcake.vn");
        hrUser.setName("Quản Lý Nhi");
        hrUser.setPassword("hashed");
        hrUser.setRole(hrRole);
        hrUser.setCompany(bakery);
        hrUser = userRepository.save(hrUser);

        candidateUser = new User();
        candidateUser.setEmail("thokem@jobcake.vn");
        candidateUser.setName("Thợ Kem An");
        candidateUser.setPassword("hashed");
        candidateUser.setRole(userRole);
        candidateUser = userRepository.save(candidateUser);

        Skill skill1 = new Skill();
        skill1.setName("Kem bơ Hàn Quốc");
        skill1 = skillRepository.save(skill1);

        Skill skill2 = new Skill();
        skill2.setName("Tạo hình Fondant");
        skill2 = skillRepository.save(skill2);

        bakeryJob = new Job();
        bakeryJob.setName("Thợ Trang Trí Bánh Kem");
        bakeryJob.setLocation("DANANG");
        bakeryJob.setSalary(12_000_000);
        bakeryJob.setQuantity(2);
        bakeryJob.setLevel(LevelEnum.JUNIOR);
        bakeryJob.setActive(true);
        bakeryJob.setCompany(bakery);
        bakeryJob.setSkills(List.of(skill1, skill2));
        bakeryJob = jobRepository.save(bakeryJob);

        candidateResume = new Resume();
        candidateResume.setEmail(candidateUser.getEmail());
        candidateResume.setPhone("0905123456");
        candidateResume.setUrl("https://storage.example.test/resume/cv-tho-kem.pdf");
        candidateResume.setMessage("Em có 2 năm kinh nghiệm bắt hoa kem bơ Hàn Quốc và trang trí bánh sinh nhật.");
        candidateResume.setStatus(ResumeStateEnum.REVIEWING);
        candidateResume.setUser(candidateUser);
        candidateResume.setJob(bakeryJob);
        candidateResume = resumeRepository.save(candidateResume);
    }

    @Test
    @WithMockUser(username = "hr.sweety@jobcake.vn")
    void nonAdminHrCanFetchJobsByCompanyWithoutLazyException() throws Exception {
        mockMvc.perform(get("/api/v1/jobs/by-company?page=1&size=10&sort=updatedAt,desc"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.result", hasSize(1)))
                .andExpect(jsonPath("$.data.result[0].name", is("Thợ Trang Trí Bánh Kem")))
                .andExpect(jsonPath("$.data.result[0].skills", hasSize(2)));

        // HR không được tự nhắn tin vào hộp thư của chính tiệm mình
        mockMvc.perform(post("/api/v1/web-chat/send")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "companyId", bakeryJob.getCompany().getId(),
                                "candidateId", hrUser.getId(),
                                "content", "Test self chat"
                        ))))
                .andExpect(status().isBadRequest());
    }

    @Test
    @WithMockUser(username = "thokem@jobcake.vn")
    void candidateResolvesCompanyHrAndCanMarkConversationRead() throws Exception {
        // Ứng viên tra cứu người phụ trách tin tuyển dụng -> phải ưu tiên HR của tiệm bánh (hr.sweety), KHÔNG phải SUPER_ADMIN
        mockMvc.perform(get("/api/v1/web-chat/job-recruiter/" + bakeryJob.getId()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.userId", is(hrUser.getId().intValue())))
                .andExpect(jsonPath("$.data.email", is("hr.sweety@jobcake.vn")));

        // Ứng viên đã nộp CV -> danh bạ tự gợi ý hộp thư tiệm bánh ngay cả khi chưa nhắn tin nào
        mockMvc.perform(get("/api/v1/web-chat/contacts"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].companyId", is(bakeryJob.getCompany().getId().intValue())));

        // Ứng viên nhắn tin vào hộp thư tiệm bánh
        mockMvc.perform(post("/api/v1/web-chat/send")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "companyId", bakeryJob.getCompany().getId(),
                                "candidateId", candidateUser.getId(),
                                "jobId", bakeryJob.getId(),
                                "content", "Em muốn hỏi lịch làm việc ca sáng ạ!"
                        ))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.receiverId", is(hrUser.getId().intValue())));

        mockMvc.perform(put("/api/v1/web-chat/thread/read")
                        .param("companyId", bakeryJob.getCompany().getId().toString())
                        .param("candidateId", candidateUser.getId().toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.unreadCount", is(0)));
    }

    @Test
    @WithMockUser(username = "superadmin@jobcake.vn")
    void webChat_And_WebRtcRoom_AllWorkEndToEnd() throws Exception {
        // 1. Web Chat Messenger Client-Server giữa Admin/HR và Ứng viên
        mockMvc.perform(post("/api/v1/web-chat/send")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "companyId", bakeryJob.getCompany().getId(),
                                "candidateId", candidateUser.getId(),
                                "jobId", bakeryJob.getId(),
                                "content", "Chào An, mời bạn vào phòng phỏng vấn P2P lúc 9h sáng mai nhé!"
                        ))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.content", containsString("phỏng vấn P2P")));

        mockMvc.perform(get("/api/v1/web-chat/thread")
                        .param("companyId", bakeryJob.getCompany().getId().toString())
                        .param("candidateId", candidateUser.getId().toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data", hasSize(1)));

        // 5. Lên lịch phỏng vấn Online P2P (thay thế hoàn toàn Google Meet/n8n) & kiểm tra Phòng P2P WebRTC
        mockMvc.perform(post("/api/v1/email/schedule-interview")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "resumeId", candidateResume.getId(),
                                "interviewDate", "28/11/2026",
                                "interviewTime", "09:30",
                                "interviewType", "ONLINE_P2P",
                                "note", "Chuẩn bị ảnh các mẫu bánh đã từng làm"
                        ))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.interviewType", is("ONLINE_P2P")))
                .andExpect(jsonPath("$.data.meetLink", endsWith("/interview/" + candidateResume.getId())));

        mockMvc.perform(get("/api/v1/webrtc/room/" + candidateResume.getId()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.roomId", is("resume-" + candidateResume.getId())))
                .andExpect(jsonPath("$.data.participantRole", is("INTERVIEWER")))
                .andExpect(jsonPath("$.data.maxParticipants", is(2)))
                .andExpect(jsonPath("$.data.roomFull", is(false)));

        // Kiểm tra khóa cứng tối đa 2 người/phòng P2P WebRTC
        String roomId = "resume-" + candidateResume.getId();
        var candidateSession = signalHeaders("candidate-session", ParticipantRole.CANDIDATE);
        var interviewerSession = signalHeaders("interviewer-session", ParticipantRole.INTERVIEWER);
        var duplicateSession = signalHeaders("duplicate-session", ParticipantRole.CANDIDATE);
        webRtcSignalingController.relaySignal(roomId, Map.of("type", "peer-ready", "senderInstance", "peer-1"), candidateSession);
        webRtcSignalingController.relaySignal(roomId, Map.of("type", "peer-ready", "senderInstance", "peer-3"), duplicateSession);
        mockMvc.perform(get("/api/v1/webrtc/room/" + candidateResume.getId()))
                .andExpect(jsonPath("$.data.activeParticipants", is(1)))
                .andExpect(jsonPath("$.data.roomFull", is(false)));
        webRtcSignalingController.relaySignal(roomId, Map.of("type", "peer-ready", "senderInstance", "peer-2"), interviewerSession);
        webRtcSignalingController.relaySignal(roomId, Map.of("type", "peer-leave", "senderInstance", "peer-1"), duplicateSession);

        mockMvc.perform(get("/api/v1/webrtc/room/" + candidateResume.getId()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.activeParticipants", is(2)))
                .andExpect(jsonPath("$.data.roomFull", is(true)));

        // Khi 1 người rời phòng -> slot được giải phóng ngay
        webRtcSignalingController.relaySignal(roomId, Map.of("type", "peer-leave", "senderInstance", "peer-2"), interviewerSession);
        mockMvc.perform(get("/api/v1/webrtc/room/" + candidateResume.getId()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.activeParticipants", is(1)))
                .andExpect(jsonPath("$.data.roomFull", is(false)));
        webRtcSignalingController.relaySignal(roomId, Map.of("type", "peer-leave", "senderInstance", "peer-1"), candidateSession);

        // 6. Tra cứu người phụ trách tin tuyển dụng + danh bạ & đếm tin nhắn chưa đọc
        mockMvc.perform(get("/api/v1/web-chat/job-recruiter/" + bakeryJob.getId()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.email", is("hr.sweety@jobcake.vn")));
        mockMvc.perform(get("/api/v1/web-chat/contacts"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data", not(empty())));
        mockMvc.perform(get("/api/v1/web-chat/unread-count"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.unreadCount", is(0)));
    }
}
