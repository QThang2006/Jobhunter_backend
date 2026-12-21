package vn.hoidanit.jobhunter.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;
import vn.hoidanit.jobhunter.domain.*;
import vn.hoidanit.jobhunter.repository.*;
import vn.hoidanit.jobhunter.service.EmailService;
import vn.hoidanit.jobhunter.util.constant.LevelEnum;

import java.util.Map;

import static org.hamcrest.Matchers.*;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Transactional
class SharedInboxWebChatIntegrationTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private UserRepository userRepository;
    @Autowired private RoleRepository roleRepository;
    @Autowired private CompanyRepository companyRepository;
    @Autowired private JobRepository jobRepository;
    @Autowired private jakarta.persistence.EntityManager entityManager;

    @MockBean private EmailService emailService;

    private Company companyA;
    private Company companyB;
    private Role userRole;
    private Role hrRole;
    private User hr1;
    private User hr2;
    private User candidateAn;
    private User candidateBinh;
    private User superAdmin;
    private Job jobA;

    @BeforeEach
    void setup() {
        userRole = roleRepository.findByName("USER");
        if (userRole == null) {
            userRole = new Role();
            userRole.setName("USER");
            userRole.setActive(true);
            userRole = roleRepository.save(userRole);
        }

        Role adminRole = roleRepository.findByName("SUPER_ADMIN");
        if (adminRole == null) {
            adminRole = new Role();
            adminRole.setName("SUPER_ADMIN");
            adminRole.setActive(true);
            adminRole = roleRepository.save(adminRole);
        }

        hrRole = new Role();
        hrRole.setName("HR_INBOX_TEST");
        hrRole.setActive(true);
        hrRole = roleRepository.save(hrRole);

        companyA = new Company();
        companyA.setName("Tiệm Bánh A");
        companyA.setAddress("Đà Nẵng");
        companyA = companyRepository.save(companyA);

        companyB = new Company();
        companyB.setName("Tiệm Bánh B");
        companyB.setAddress("Đà Nẵng");
        companyB = companyRepository.save(companyB);

        hr1 = makeUser("hr1@inbox.local", "HR Một", hrRole, companyA);
        hr2 = makeUser("hr2@inbox.local", "HR Hai", hrRole, companyA);
        candidateAn = makeUser("an@inbox.local", "Ứng Viên An", userRole, null);
        candidateBinh = makeUser("binh@inbox.local", "Ứng Viên Bình", userRole, null);
        superAdmin = makeUser("admin@inbox.local", "Super Admin", adminRole, null);

        jobA = new Job();
        jobA.setName("Thợ Bánh Sáng");
        jobA.setCompany(companyA);
        jobA.setLocation("Đà Nẵng");
        jobA.setSalary(12000000);
        jobA.setQuantity(2);
        jobA.setLevel(LevelEnum.JUNIOR);
        jobA.setActive(true);
        jobA = jobRepository.save(jobA);
        entityManager.flush();
    }

    private User makeUser(String email, String name, Role role, Company company) {
        User u = new User();
        u.setEmail(email);
        u.setName(name);
        u.setPassword("secret");
        u.setRole(role);
        u.setCompany(company);
        return userRepository.save(u);
    }

    @Test
    void sharedInbox_twoHrsShareThread_isolatedPerCandidate_andDemotedHrLosesAccess() throws Exception {
        // 1. Candidate An sends message to Bakery A shared inbox
        mockMvc.perform(post("/api/v1/web-chat/send")
                        .with(user(candidateAn.getEmail()))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "companyId", companyA.getId(),
                                "candidateId", candidateAn.getId(),
                                "jobId", jobA.getId(),
                                "content", "Em hỏi lịch ca sáng ạ"
                        ))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.companyId").value(companyA.getId()))
                .andExpect(jsonPath("$.data.candidateId").value(candidateAn.getId()))
                .andExpect(jsonPath("$.data.senderType").value("CANDIDATE"));

        // Both HR1 and HR2 see unreadCount == 1
        mockMvc.perform(get("/api/v1/web-chat/unread-count").with(user(hr1.getEmail())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.unreadCount").value(1));
        mockMvc.perform(get("/api/v1/web-chat/unread-count").with(user(hr2.getEmail())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.unreadCount").value(1));

        // Candidate Binh CANNOT access Candidate An's thread with Bakery A
        mockMvc.perform(get("/api/v1/web-chat/thread")
                        .param("companyId", companyA.getId().toString())
                        .param("candidateId", candidateAn.getId().toString())
                        .with(user(candidateBinh.getEmail())))
                .andExpect(status().isForbidden());

        // HR1 replies
        mockMvc.perform(post("/api/v1/web-chat/send")
                        .with(user(hr1.getEmail()))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "companyId", companyA.getId(),
                                "candidateId", candidateAn.getId(),
                                "content", "Ca sáng 6h-14h nhé!"
                        ))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.senderType").value("BAKERY_STAFF"))
                .andExpect(jsonPath("$.data.senderName").value("HR Một"));

        // HR2 sees BOTH An's message and HR1's reply in the same thread and replies too
        mockMvc.perform(get("/api/v1/web-chat/thread")
                        .param("companyId", companyA.getId().toString())
                        .param("candidateId", candidateAn.getId().toString())
                        .with(user(hr2.getEmail())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data", hasSize(2)))
                .andExpect(jsonPath("$.data[1].senderName").value("HR Một"));

        mockMvc.perform(post("/api/v1/web-chat/send")
                        .with(user(hr2.getEmail()))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "companyId", companyA.getId(),
                                "candidateId", candidateAn.getId(),
                                "content", "Bổ sung thêm: được bao cơm trưa nhé!"
                        ))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.senderName").value("HR Hai"));

        // 2. HR1 gets demoted to USER and transferred to Bakery B
        hr1.setRole(userRole);
        hr1.setCompany(companyB);
        userRepository.saveAndFlush(hr1);

        // HR1 immediately loses access to Bakery A's thread (read & send)
        mockMvc.perform(get("/api/v1/web-chat/thread")
                        .param("companyId", companyA.getId().toString())
                        .param("candidateId", candidateAn.getId().toString())
                        .with(user(hr1.getEmail())))
                .andExpect(status().isForbidden());
        mockMvc.perform(post("/api/v1/web-chat/send")
                        .with(user(hr1.getEmail()))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "companyId", companyA.getId(),
                                "candidateId", candidateAn.getId(),
                                "content", "Thử gửi trái phép"
                        ))))
                .andExpect(status().isForbidden());

        // Candidate An still sees all 3 messages with Bakery A
        mockMvc.perform(get("/api/v1/web-chat/thread")
                        .param("companyId", companyA.getId().toString())
                        .param("candidateId", candidateAn.getId().toString())
                        .with(user(candidateAn.getEmail())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data", hasSize(3)));

        // Demoted HR1 (now USER at Bakery B) sees NO applicants of Bakery A or B in contacts
        mockMvc.perform(get("/api/v1/web-chat/contacts")
                        .with(user(hr1.getEmail())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data", hasSize(0)));

        // 3. Remove HR2 too -> job-recruiter MUST NOT return demoted HR1; falls back to SUPER_ADMIN
        hr2.setRole(userRole);
        hr2.setCompany(null);
        userRepository.saveAndFlush(hr2);

        mockMvc.perform(get("/api/v1/web-chat/job-recruiter/" + jobA.getId())
                        .with(user(candidateAn.getEmail())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.companyId").value(companyA.getId()))
                .andExpect(jsonPath("$.data.email", not("hr1@inbox.local")))
                .andExpect(jsonPath("$.data.email", not("hr2@inbox.local")));
        assertEquals(companyA.getId(), jobA.getCompany().getId());
    }
}
