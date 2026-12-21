package vn.hoidanit.jobhunter.config;

import org.springframework.boot.CommandLineRunner;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import vn.hoidanit.jobhunter.domain.Permission;
import vn.hoidanit.jobhunter.domain.Role;
import vn.hoidanit.jobhunter.domain.User;
import vn.hoidanit.jobhunter.repository.PermissionRepository;
import vn.hoidanit.jobhunter.repository.RoleRepository;
import vn.hoidanit.jobhunter.repository.UserRepository;
import vn.hoidanit.jobhunter.util.constant.GenderEnum;

import java.util.ArrayList;
import java.util.List;

@Service
public class DatabaseInitializer implements CommandLineRunner {

    @org.springframework.beans.factory.annotation.Value("${app.bootstrap.admin-password:}")
    private String bootstrapPassword;
    private final PermissionRepository permissionRepository;
    private final RoleRepository roleRepository;
    private final UserRepository userRepository;
    private final vn.hoidanit.jobhunter.repository.ResumeRepository resumeRepository;
    private final PasswordEncoder passwordEncoder;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private javax.sql.DataSource dataSource;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private vn.hoidanit.jobhunter.service.WebChatService webChatService;

    public DatabaseInitializer(
            PermissionRepository permissionRepository,
            RoleRepository roleRepository,
            UserRepository userRepository,
            vn.hoidanit.jobhunter.repository.ResumeRepository resumeRepository,
            PasswordEncoder passwordEncoder) {
        this.permissionRepository = permissionRepository;
        this.roleRepository = roleRepository;
        this.userRepository = userRepository;
        this.resumeRepository = resumeRepository;
        this.passwordEncoder = passwordEncoder;
    }

    @Override
    @Transactional
    public void run(String... args) throws Exception {
        System.out.println(">>> START INIT DATABASE");
        ensurePostgresResumeStatusConstraints();
        try {
            // Tự động giải phóng hoàn toàn lịch phỏng vấn cho các hồ sơ đã APPROVED hoặc REJECTED
            this.resumeRepository.cleanInterviewSchedulesForApprovedAndRejected();
        } catch (Exception e) {
            System.err.println(">>> [INIT] Warning cleaning interview schedules: " + e.getMessage());
        }
        long countPermissions = this.permissionRepository.count();
        long countRoles = this.roleRepository.count();
        long countUsers = this.userRepository.count();

        if (countPermissions == 0) {
            ArrayList<Permission> arr = new ArrayList<>();
            arr.add(new Permission("Create a company", "/api/v1/companies", "POST", "COMPANIES"));
            arr.add(new Permission("Update a company", "/api/v1/companies", "PUT", "COMPANIES"));
            arr.add(new Permission("Delete a company", "/api/v1/companies/{id}", "DELETE", "COMPANIES"));
            arr.add(new Permission("Get a company by id", "/api/v1/companies/{id}", "GET", "COMPANIES"));
            arr.add(new Permission("Get companies with pagination", "/api/v1/companies", "GET", "COMPANIES"));

            arr.add(new Permission("Create a job", "/api/v1/jobs", "POST", "JOBS"));
            arr.add(new Permission("Update a job", "/api/v1/jobs", "PUT", "JOBS"));
            arr.add(new Permission("Delete a job", "/api/v1/jobs/{id}", "DELETE", "JOBS"));
            arr.add(new Permission("Get a job by id", "/api/v1/jobs/{id}", "GET", "JOBS"));
            arr.add(new Permission("Get jobs with pagination", "/api/v1/jobs", "GET", "JOBS"));

            arr.add(new Permission("Create a permission", "/api/v1/permissions", "POST", "PERMISSIONS"));
            arr.add(new Permission("Update a permission", "/api/v1/permissions", "PUT", "PERMISSIONS"));
            arr.add(new Permission("Delete a permission", "/api/v1/permissions/{id}", "DELETE", "PERMISSIONS"));
            arr.add(new Permission("Get a permission by id", "/api/v1/permissions/{id}", "GET", "PERMISSIONS"));
            arr.add(new Permission("Get permissions with pagination", "/api/v1/permissions", "GET", "PERMISSIONS"));

            arr.add(new Permission("Create a resume", "/api/v1/resumes", "POST", "RESUMES"));
            arr.add(new Permission("Update a resume", "/api/v1/resumes", "PUT", "RESUMES"));
            arr.add(new Permission("Delete a resume", "/api/v1/resumes/{id}", "DELETE", "RESUMES"));
            arr.add(new Permission("Get a resume by id", "/api/v1/resumes/{id}", "GET", "RESUMES"));
            arr.add(new Permission("Get resumes with pagination", "/api/v1/resumes", "GET", "RESUMES"));

            arr.add(new Permission("Create a role", "/api/v1/roles", "POST", "ROLES"));
            arr.add(new Permission("Update a role", "/api/v1/roles", "PUT", "ROLES"));
            arr.add(new Permission("Delete a role", "/api/v1/roles/{id}", "DELETE", "ROLES"));
            arr.add(new Permission("Get a role by id", "/api/v1/roles/{id}", "GET", "ROLES"));
            arr.add(new Permission("Get roles with pagination", "/api/v1/roles", "GET", "ROLES"));

            arr.add(new Permission("Create a user", "/api/v1/users", "POST", "USERS"));
            arr.add(new Permission("Update a user", "/api/v1/users", "PUT", "USERS"));
            arr.add(new Permission("Delete a user", "/api/v1/users/{id}", "DELETE", "USERS"));
            arr.add(new Permission("Get a user by id", "/api/v1/users/{id}", "GET", "USERS"));
            arr.add(new Permission("Get users with pagination", "/api/v1/users", "GET", "USERS"));

            arr.add(new Permission("Create a subscriber", "/api/v1/subscribers", "POST", "SUBSCRIBERS"));
            arr.add(new Permission("Update a subscriber", "/api/v1/subscribers", "PUT", "SUBSCRIBERS"));
            arr.add(new Permission("Delete a subscriber", "/api/v1/subscribers/{id}", "DELETE", "SUBSCRIBERS"));
            arr.add(new Permission("Get a subscriber by id", "/api/v1/subscribers/{id}", "GET", "SUBSCRIBERS"));
            arr.add(new Permission("Get subscribers with pagination", "/api/v1/subscribers", "GET", "SUBSCRIBERS"));

            arr.add(new Permission("Download a file", "/api/v1/files", "POST", "FILES"));
            arr.add(new Permission("Upload a file", "/api/v1/files", "GET", "FILES"));

            arr.add(new Permission("Create a shift", "/api/v1/shifts", "POST", "SHIFTS"));
            arr.add(new Permission("Update a shift", "/api/v1/shifts/{id}", "PUT", "SHIFTS"));
            arr.add(new Permission("Delete a shift", "/api/v1/shifts/{id}", "DELETE", "SHIFTS"));
            arr.add(new Permission("Get a shift by id", "/api/v1/shifts/{id}", "GET", "SHIFTS"));
            arr.add(new Permission("Get shifts with pagination", "/api/v1/shifts", "GET", "SHIFTS"));
            arr.add(new Permission("Transfer a shift", "/api/v1/shifts/transfer", "POST", "SHIFTS"));

            this.permissionRepository.saveAll(arr);
        }

        // Auto-seed SHIFTS permissions if not present yet in existing database
        List<Permission> existingShiftPerms = this.permissionRepository.findAll().stream()
                .filter(p -> "SHIFTS".equalsIgnoreCase(p.getModule()))
                .toList();

        if (existingShiftPerms.isEmpty()) {
            ArrayList<Permission> shiftPerms = new ArrayList<>();
            shiftPerms.add(new Permission("Create a shift", "/api/v1/shifts", "POST", "SHIFTS"));
            shiftPerms.add(new Permission("Update a shift", "/api/v1/shifts/{id}", "PUT", "SHIFTS"));
            shiftPerms.add(new Permission("Delete a shift", "/api/v1/shifts/{id}", "DELETE", "SHIFTS"));
            shiftPerms.add(new Permission("Get a shift by id", "/api/v1/shifts/{id}", "GET", "SHIFTS"));
            shiftPerms.add(new Permission("Get shifts with pagination", "/api/v1/shifts", "GET", "SHIFTS"));
            shiftPerms.add(new Permission("Transfer a shift", "/api/v1/shifts/transfer", "POST", "SHIFTS"));

            this.permissionRepository.saveAll(shiftPerms);
            System.out.println(">>> SEEDED SHIFTS PERMISSIONS SUCCESSFULLY");
        }

        if (countRoles == 0) {
            List<Permission> allPermissions = this.permissionRepository.findAll();

            Role adminRole = new Role();
            adminRole.setName("SUPER_ADMIN");
            adminRole.setDescription("Admin thì full permissions");
            adminRole.setActive(true);
            adminRole.setPermissions(allPermissions);

            this.roleRepository.save(adminRole);
        }

        Role defaultRole = roleRepository.findByName("USER");
        if (defaultRole == null) {
            defaultRole = new Role();
            defaultRole.setName("USER");
            defaultRole.setDescription("Candidate and employee self-service");
            defaultRole.setActive(true);
            defaultRole.setPermissions(new ArrayList<>());
            defaultRole = roleRepository.save(defaultRole);
        }
        List<User> unassigned = userRepository.findByRoleIsNull();
        for (User user : unassigned) user.setRole(defaultRole);
        userRepository.saveAll(unassigned);
        Role superAdmin = roleRepository.findByName("SUPER_ADMIN");
        if (superAdmin != null) {
            superAdmin.setPermissions(permissionRepository.findAll());
            roleRepository.save(superAdmin);
        }

        if (countUsers == 0 && !bootstrapPassword.isBlank()) {
            User adminUser = new User();
            adminUser.setEmail("admin@gmail.com");
            adminUser.setAddress("hn");
            adminUser.setAge(25);
            adminUser.setGender(GenderEnum.MALE);
            adminUser.setName("I'm super admin");
            adminUser.setPassword(this.passwordEncoder.encode(bootstrapPassword));

            Role adminRole = this.roleRepository.findByName("SUPER_ADMIN");
            if (adminRole != null) {
                adminUser.setRole(adminRole);
            }

            this.userRepository.save(adminUser);
        }

        if (countPermissions > 0 && countRoles > 0 && countUsers > 0) {
            System.out.println(">>> SKIP INIT DATABASE ~ ALREADY HAVE DATA...");
        } else
            System.out.println(">>> END INIT DATABASE");

        if (webChatService != null) {
            webChatService.backfillLegacyMessages();
        }
    }

    private void ensurePostgresResumeStatusConstraints() {
        if (dataSource == null) return;
        try (java.sql.Connection conn = dataSource.getConnection()) {
            String product = conn.getMetaData().getDatabaseProductName();
            if (product == null || !product.toLowerCase().contains("postgresql")) return;
            try (java.sql.Statement st = conn.createStatement()) {
                String[] tables = {"resumes", "notifications"};
                for (String table : tables) {
                    String constraint = table + "_status_check";
                    st.execute("ALTER TABLE " + table + " DROP CONSTRAINT IF EXISTS " + constraint);
                    st.execute("ALTER TABLE " + table + " ADD CONSTRAINT " + constraint
                            + " CHECK (status IS NULL OR status IN ('PENDING','REVIEWING','OFFERED','APPROVED','REJECTED'))");
                }
            }
            System.out.println(">>> UPDATED POSTGRES STATUS CHECK CONSTRAINTS (OFFERED ENABLED)");
        } catch (Exception ex) {
            System.err.println(">>> [DB CONSTRAINT CHECK WARNING] " + ex.getMessage());
        }
    }

}
