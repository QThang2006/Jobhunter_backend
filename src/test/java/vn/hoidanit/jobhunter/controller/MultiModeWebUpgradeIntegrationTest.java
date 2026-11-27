package vn.hoidanit.jobhunter.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;
import vn.hoidanit.jobhunter.domain.*;
import vn.hoidanit.jobhunter.repository.*;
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

    private User adminUser;
    private User hrUser;
    private User candidateUser;
    private Job bakeryJob;
    private Resume candidateResume;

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
        hrRole.setPermissions(List.of(getJobsPerm));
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
    void nonAdminHrCanFetchJobsByCompanyAndBakeryNetworkWithoutLazyException() throws Exception {
        mockMvc.perform(get("/api/v1/jobs/by-company?page=1&size=10&sort=updatedAt,desc"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.result", hasSize(1)))
                .andExpect(jsonPath("$.data.result[0].name", is("Thợ Trang Trí Bánh Kem")))
                .andExpect(jsonPath("$.data.result[0].skills", hasSize(2)));

        mockMvc.perform(get("/api/v1/bakery-network/status"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.trackerOnline", is(false)));

        // HR không được tự nhắn tin với chính mình
        mockMvc.perform(post("/api/v1/web-chat/send")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "receiverId", hrUser.getId(),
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

        // Ứng viên đã nộp CV -> danh bạ tự gợi ý HR của tiệm bánh ngay cả khi chưa nhắn tin nào
        mockMvc.perform(get("/api/v1/web-chat/contacts"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].userId", is(hrUser.getId().intValue())));

        // Ứng viên nhắn tin cho HR
        mockMvc.perform(post("/api/v1/web-chat/send")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "receiverId", hrUser.getId(),
                                "jobId", bakeryJob.getId(),
                                "content", "Em muốn hỏi lịch làm việc ca sáng ạ!"
                        ))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.receiverId", is(hrUser.getId().intValue())));

        mockMvc.perform(put("/api/v1/web-chat/messages/" + hrUser.getId() + "/read"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.unreadCount", is(0)));
    }

    @Test
    @WithMockUser(username = "superadmin@jobcake.vn")
    void trackerSync_AdminDirective_AiEval_WebChat_And_WebRtcRoom_AllWorkEndToEnd() throws Exception {
        // 1. Admin xếp hàng lệnh chỉ đạo từ Web xuống xưởng bánh
        mockMvc.perform(post("/api/v1/bakery-network/directive")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("message", "Ưu tiên đơn bánh cưới #108"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.queued", is(true)));

        // 2. RMI Tracker tại xưởng bánh đồng bộ HTTP POST lên Backend & nhận về lệnh chỉ đạo vừa gửi!
        Map<String, Object> syncPayload = Map.of(
                "trackerHost", "192.168.1.10",
                "rmiPort", 1099,
                "eventType", "ONLINE",
                "eventDetail", "Máy trạm Phòng Kem kết nối RMI",
                "stations", List.of(Map.of(
                        "stationId", "STATION_1",
                        "bakerName", "Thu Ngân Lan",
                        "kitchenZone", "Quầy Thu Ngân",
                        "companyName", "Sweetybynhi",
                        "ipAddress", "192.168.1.11",
                        "tcpPort", 8881,
                        "udpPort", 9991,
                        "status", "AVAILABLE",
                        "pingMs", 2
                )),
                "recipes", List.of(Map.of(
                        "fileName", "CongThucKemBap.pdf",
                        "fileSize", 204800,
                        "sha256Hash", "abcdef1234567890abcdef1234567890",
                        "ownerStationId", "STATION_1",
                        "ownerName", "Thu Ngân Lan"
                ))
        );

        mockMvc.perform(post("/api/v1/bakery-network/sync")
                        .header("X-Tracker-Key", "jobcake-sweetybynhi-tracker-2026")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(syncPayload)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.pendingDirectives", hasSize(1)))
                .andExpect(jsonPath("$.data.pendingDirectives[0]", containsString("Ưu tiên đơn bánh cưới #108")));

        // 3. Web Admin kiểm tra trạng thái mạng xưởng bánh (Online Stations + PostgreSQL Recipe Index + Logs)
        mockMvc.perform(get("/api/v1/bakery-network/status"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.trackerOnline", is(true)))
                .andExpect(jsonPath("$.data.onlineStations", hasSize(1)))
                .andExpect(jsonPath("$.data.sharedRecipes", hasSize(1)))
                .andExpect(jsonPath("$.data.recentLogs", not(empty())));

        // 4. Web Chat Messenger Client-Server giữa Admin/HR và Ứng viên
        mockMvc.perform(post("/api/v1/web-chat/send")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "receiverId", candidateUser.getId(),
                                "jobId", bakeryJob.getId(),
                                "content", "Chào An, mời bạn vào phòng phỏng vấn P2P lúc 9h sáng mai nhé!"
                        ))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.content", containsString("phỏng vấn P2P")));

        mockMvc.perform(get("/api/v1/web-chat/messages/" + candidateUser.getId()))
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
                .andExpect(jsonPath("$.data.participantRole", is("INTERVIEWER")));

        // 6. AI Phân tích & Chấm điểm CV
        mockMvc.perform(post("/api/v1/ai/evaluate-resume/" + candidateResume.getId()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.matchScore", greaterThanOrEqualTo(60)))
                .andExpect(jsonPath("$.data.matchedSkills", hasItem("Kem bơ Hàn Quốc")));

        // 6b. Hồ sơ không liên quan (ví dụ nộp nhầm bài tập tiếng Anh) phải bị chấm điểm thấp (< 35)
        Resume unrelatedResume = new Resume();
        unrelatedResume.setEmail("random@jobcake.vn");
        unrelatedResume.setPhone("0901111111");
        unrelatedResume.setUrl("https://storage.example.test/resume/2ee1e700-946a-49a4-a971-000000000000-English_Outlines_and_Responses_A2.docx");
        unrelatedResume.setStatus(ResumeStateEnum.PENDING);
        unrelatedResume.setUser(candidateUser);
        unrelatedResume.setJob(bakeryJob);
        unrelatedResume = resumeRepository.save(unrelatedResume);

        mockMvc.perform(post("/api/v1/ai/evaluate-resume/" + unrelatedResume.getId()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.matchScore", lessThanOrEqualTo(30)))
                .andExpect(jsonPath("$.data.matchedSkills", empty()));

        // 7. Tra cứu người phụ trách tin tuyển dụng + danh bạ & đếm tin nhắn chưa đọc
        mockMvc.perform(get("/api/v1/web-chat/job-recruiter/" + bakeryJob.getId()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.email", is("hr.sweety@jobcake.vn")));
        mockMvc.perform(get("/api/v1/web-chat/contacts"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data", not(empty())));
        mockMvc.perform(get("/api/v1/web-chat/unread-count"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.unreadCount", is(0)));

        // 8. Khi Tracker bấm Tắt (TRACKER_STOP) -> Web Admin chuyển trạng thái trackerOnline=false ngay lập tức!
        Map<String, Object> stopPayload = Map.of(
                "trackerHost", "192.168.1.10",
                "rmiPort", 1099,
                "eventType", "TRACKER_STOP",
                "eventDetail", "Tracker dừng để test P2P Thuần",
                "stations", List.of(),
                "recipes", List.of()
        );
        mockMvc.perform(post("/api/v1/bakery-network/sync")
                        .header("X-Tracker-Key", "jobcake-sweetybynhi-tracker-2026")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(stopPayload)))
                .andExpect(status().isOk());

        mockMvc.perform(get("/api/v1/bakery-network/status"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.trackerOnline", is(false)))
                .andExpect(jsonPath("$.data.onlineStations", empty()));
    }
}
