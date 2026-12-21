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
import vn.hoidanit.jobhunter.util.constant.*;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Transactional
class EmploymentLifecycleIntegrationTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private UserRepository userRepository;
    @Autowired private RoleRepository roleRepository;
    @Autowired private PermissionRepository permissionRepository;
    @Autowired private CompanyRepository companyRepository;
    @Autowired private JobRepository jobRepository;
    @Autowired private ResumeRepository resumeRepository;
    @Autowired private WorkShiftRepository workShiftRepository;
    @Autowired private EmploymentHistoryRepository historyRepository;
    @Autowired private NotificationRepository notificationRepository;
    @Autowired private jakarta.persistence.EntityManager entityManager;

    @MockBean private EmailService emailService;

    private Company companyA;
    private Company companyB;
    private Company companyC;
    private Role userRole;
    private Role hrRole;
    private User hrA;
    private User hrB;
    private User candidate;
    private Job jobA;
    private Job jobB;
    private Job jobC;
    private Resume resumeA;
    private Resume resumeB;
    private Resume resumeC;

    @BeforeEach
    void setup() {
        userRole = roleRepository.findByName("USER");
        if (userRole == null) {
            userRole = new Role();
            userRole.setName("USER");
            userRole.setActive(true);
            userRole = roleRepository.save(userRole);
        }

        Permission updateResumePerm = permissionRepository.findAll().stream()
                .filter(p -> "/api/v1/resumes".equals(p.getApiPath()) && "PUT".equals(p.getMethod()))
                .findFirst()
                .orElseGet(() -> permissionRepository.save(new Permission("Update resume", "/api/v1/resumes", "PUT", "RESUMES")));
        Permission getResumePerm = permissionRepository.findAll().stream()
                .filter(p -> "/api/v1/resumes/{id}".equals(p.getApiPath()) && "GET".equals(p.getMethod()))
                .findFirst()
                .orElseGet(() -> permissionRepository.save(new Permission("Get resume", "/api/v1/resumes/{id}", "GET", "RESUMES")));

        hrRole = new Role();
        hrRole.setName("HR_EMP_TEST");
        hrRole.setActive(true);
        hrRole.setPermissions(List.of(updateResumePerm, getResumePerm));
        hrRole = roleRepository.save(hrRole);

        companyA = createCompany("Tiệm A");
        companyB = createCompany("Tiệm B");
        companyC = createCompany("Tiệm C");

        hrA = createUser("hra@test.local", "HR A", hrRole, companyA);
        hrB = createUser("hrb@test.local", "HR B", hrRole, companyB);
        candidate = createUser("baker@test.local", "Thợ Bánh An", userRole, null);

        jobA = createJob("Thợ làm bánh A", companyA);
        jobB = createJob("Bếp trưởng bánh B", companyB);
        jobC = createJob("Thợ bánh lạnh C", companyC);

        resumeA = createResume(candidate, jobA, ResumeStateEnum.REVIEWING);
        resumeB = createResume(candidate, jobB, ResumeStateEnum.REVIEWING);
        resumeC = createResume(candidate, jobC, ResumeStateEnum.OFFERED);
    }

    private Company createCompany(String name) {
        Company c = new Company();
        c.setName(name);
        c.setAddress("Đà Nẵng");
        return companyRepository.save(c);
    }

    private User createUser(String email, String name, Role role, Company company) {
        User u = new User();
        u.setEmail(email);
        u.setName(name);
        u.setPassword("password");
        u.setRole(role);
        u.setCompany(company);
        return userRepository.save(u);
    }

    private Job createJob(String name, Company company) {
        Job j = new Job();
        j.setName(name);
        j.setCompany(company);
        j.setLocation("Đà Nẵng");
        j.setSalary(12000000);
        j.setQuantity(2);
        j.setLevel(LevelEnum.JUNIOR);
        j.setActive(true);
        return jobRepository.save(j);
    }

    private Resume createResume(User u, Job j, ResumeStateEnum status) {
        Resume r = new Resume();
        r.setEmail(u.getEmail());
        r.setUrl("cv.pdf");
        r.setStatus(status);
        r.setUser(u);
        r.setJob(j);
        return resumeRepository.save(r);
    }

    @Test
    void fullLifecycle_approve_offer_switchBakery_decline_and_resign() throws Exception {
        LocalDate today = LocalDate.now(ZoneId.of("Asia/Ho_Chi_Minh"));

        // 1. Bakery A direct APPROVED is blocked even for a free candidate — must send OFFERED first
        mockMvc.perform(put("/api/v1/resumes")
                        .with(user(hrA.getEmail()))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("id", resumeA.getId(), "status", "APPROVED"))))
                .andExpect(status().isBadRequest());

        // Bakery A sends OFFERED -> candidate accepts -> opens ACTIVE EmploymentHistory and auto-declines Bakery C offer
        mockMvc.perform(put("/api/v1/resumes")
                        .with(user(hrA.getEmail()))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "id", resumeA.getId(),
                                "status", "OFFERED",
                                "note", "Lương 11 triệu/tháng"
                        ))))
                .andExpect(status().isOk());

        mockMvc.perform(post("/api/v1/resumes/" + resumeA.getId() + "/accept-offer")
                        .with(user(candidate.getEmail())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.companyName").value("Tiệm A"));

        // HR cannot revert an already APPROVED resume back to REJECTED
        mockMvc.perform(put("/api/v1/resumes")
                        .with(user(hrA.getEmail()))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "id", resumeA.getId(),
                                "status", "REJECTED"
                        ))))
                .andExpect(status().isBadRequest());

        entityManager.flush();
        entityManager.clear();

        // Bakery C's offer that was pending while candidate was free is now auto-declined
        assertEquals(ResumeStateEnum.REJECTED, resumeRepository.findById(resumeC.getId()).orElseThrow().getStatus());
        // Recreate a pending offer at Bakery C to also verify auto-decline during job switch
        resumeC = createResume(userRepository.findByEmail("baker@test.local"), jobC, ResumeStateEnum.OFFERED);

        candidate = userRepository.findByEmail("baker@test.local");
        assertEquals(companyA.getId(), candidate.getCompany().getId());
        List<EmploymentHistory> historiesAfterA = historyRepository.findByUserOrderByStartDateDescIdDesc(candidate);
        assertEquals(1, historiesAfterA.size());
        assertEquals(EmploymentStatusEnum.ACTIVE, historiesAfterA.get(0).getStatus());
        assertEquals(companyA.getId(), historiesAfterA.get(0).getCompany().getId());

        // Give candidate an internal role at Bakery A to verify demotion on switch
        candidate.setRole(hrRole);
        userRepository.save(candidate);

        // Create a past COMPLETED shift and a future ASSIGNED shift at Bakery A
        WorkShift pastShift = new WorkShift();
        pastShift.setUser(candidate);
        pastShift.setCompany(companyA);
        pastShift.setShiftDate(today.minusDays(2));
        pastShift.setShiftName("Ca Sáng");
        pastShift.setStartTime("06:00");
        pastShift.setEndTime("14:00");
        pastShift.setStatus(WorkShiftStatusEnum.COMPLETED);
        pastShift = workShiftRepository.save(pastShift);

        WorkShift futureShiftA = new WorkShift();
        futureShiftA.setUser(candidate);
        futureShiftA.setCompany(companyA);
        futureShiftA.setShiftDate(today.plusDays(2));
        futureShiftA.setShiftName("Ca Chiều");
        futureShiftA.setStartTime("14:00");
        futureShiftA.setEndTime("22:00");
        futureShiftA.setStatus(WorkShiftStatusEnum.ASSIGNED);
        futureShiftA = workShiftRepository.save(futureShiftA);

        // 2. Bakery B direct APPROVED is blocked
        mockMvc.perform(put("/api/v1/resumes")
                        .with(user(hrB.getEmail()))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("id", resumeB.getId(), "status", "APPROVED"))))
                .andExpect(status().isBadRequest());

        // 3. Bakery B views resume -> sees candidateCompanyName == "Tiệm A"
        mockMvc.perform(get("/api/v1/resumes/" + resumeB.getId())
                        .with(user(hrB.getEmail())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.candidateCompanyName").value("Tiệm A"));

        // 4. Bakery B sends OFFERED with note -> succeeds even though candidate is at Bakery A
        mockMvc.perform(put("/api/v1/resumes")
                        .with(user(hrB.getEmail()))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "id", resumeB.getId(),
                                "status", "OFFERED",
                                "note", "Lương 15 triệu/tháng, đi làm 01/01"
                        ))))
                .andExpect(status().isOk());

        // Candidate sees 1 upcoming shift before accepting
        mockMvc.perform(get("/api/v1/employment/upcoming-shifts-count")
                        .with(user(candidate.getEmail())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.count").value(1))
                .andExpect(jsonPath("$.data.companyName").value("Tiệm A"));

        // 5. Candidate accepts Bakery B offer -> atomic switch
        mockMvc.perform(post("/api/v1/resumes/" + resumeB.getId() + "/accept-offer")
                        .with(user(candidate.getEmail())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.companyName").value("Tiệm B"))
                .andExpect(jsonPath("$.data.previousCompanyName").value("Tiệm A"))
                .andExpect(jsonPath("$.data.cancelledShifts").value(1));

        entityManager.flush();
        entityManager.clear();

        // Check user moved to Bakery B and internal role from Bakery A demoted to USER
        candidate = userRepository.findByEmail("baker@test.local");
        assertEquals(companyB.getId(), candidate.getCompany().getId());
        assertEquals("USER", candidate.getRole().getName());

        // Check shifts at Bakery A: past COMPLETED preserved, future ASSIGNED -> CANCELLED
        assertEquals(WorkShiftStatusEnum.COMPLETED, workShiftRepository.findById(pastShift.getId()).orElseThrow().getStatus());
        WorkShift updatedFutureA = workShiftRepository.findById(futureShiftA.getId()).orElseThrow();
        assertEquals(WorkShiftStatusEnum.CANCELLED, updatedFutureA.getStatus());
        assertTrue(updatedFutureA.getNote().contains("[Hệ thống]"));

        // Check other offer (Bakery C) auto-declined
        assertEquals(ResumeStateEnum.REJECTED, resumeRepository.findById(resumeC.getId()).orElseThrow().getStatus());

        // Check employment history: Bakery A ENDED (SWITCHED_COMPANY), Bakery B ACTIVE
        List<EmploymentHistory> historiesAfterSwitch = historyRepository.findByUserOrderByStartDateDescIdDesc(candidate);
        assertEquals(2, historiesAfterSwitch.size());
        assertTrue(historiesAfterSwitch.stream().anyMatch(h ->
                h.getCompany().getId().equals(companyA.getId())
                        && h.getStatus() == EmploymentStatusEnum.ENDED
                        && h.getEndReason() == EmploymentEndReasonEnum.SWITCHED_COMPANY
                        && h.getEndDate() != null));
        assertTrue(historiesAfterSwitch.stream().anyMatch(h ->
                h.getCompany().getId().equals(companyB.getId())
                        && h.getStatus() == EmploymentStatusEnum.ACTIVE
                        && h.getEndDate() == null));

        // Check HR A and HR B received in-app notifications
        assertFalse(notificationRepository.countByUserAndIsReadFalse(userRepository.findByEmail("hra@test.local")) == 0);
        assertFalse(notificationRepository.countByUserAndIsReadFalse(userRepository.findByEmail("hrb@test.local")) == 0);

        // Check my-shifts only returns Bakery B shifts (0 so far, Bakery A's shifts are filtered out)
        mockMvc.perform(get("/api/v1/shifts/my-shifts")
                        .with(user(candidate.getEmail())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.meta.total").value(0));

        // 6. Add future shift at Bakery B then resign -> company becomes null, shift CANCELLED, history ENDED (RESIGNED)
        WorkShift futureShiftB = new WorkShift();
        futureShiftB.setUser(candidate);
        futureShiftB.setCompany(companyB);
        futureShiftB.setShiftDate(today.plusDays(3));
        futureShiftB.setShiftName("Ca Sáng");
        futureShiftB.setStartTime("06:00");
        futureShiftB.setEndTime("14:00");
        futureShiftB.setStatus(WorkShiftStatusEnum.CONFIRMED);
        futureShiftB = workShiftRepository.save(futureShiftB);

        mockMvc.perform(post("/api/v1/employment/resign")
                        .with(user(candidate.getEmail()))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("note", "Bận lịch học"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.previousCompanyName").value("Tiệm B"))
                .andExpect(jsonPath("$.data.cancelledShifts").value(1));

        entityManager.flush();
        entityManager.clear();

        candidate = userRepository.findByEmail("baker@test.local");
        assertNull(candidate.getCompany());
        assertEquals(WorkShiftStatusEnum.CANCELLED, workShiftRepository.findById(futureShiftB.getId()).orElseThrow().getStatus());
        EmploymentHistory latestB = historyRepository.findByUserOrderByStartDateDescIdDesc(candidate).stream()
                .filter(h -> h.getCompany().getId().equals(companyB.getId()))
                .findFirst().orElseThrow();
        assertEquals(EmploymentStatusEnum.ENDED, latestB.getStatus());
        assertEquals(EmploymentEndReasonEnum.RESIGNED, latestB.getEndReason());

        // History API works cleanly for candidate
        mockMvc.perform(get("/api/v1/employment/history")
                        .with(user(candidate.getEmail())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(2));
    }
}
