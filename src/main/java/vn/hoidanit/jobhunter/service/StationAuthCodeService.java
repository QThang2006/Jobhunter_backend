package vn.hoidanit.jobhunter.service;

import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import vn.hoidanit.jobhunter.domain.User;
import vn.hoidanit.jobhunter.repository.UserRepository;

import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Dịch vụ cấp & đổi Mã Kết Nối 6 số dùng 1 lần (One-Time Device Code)
 * giúp nhân viên đăng nhập bằng Google (Gmail) trên Web có thể đăng nhập vào App Desktop Java (JobCake Station)
 * mà không cần biết hay tạo mật khẩu.
 * - Hiệu lực: 120 giây (2 phút)
 * - Dùng đúng 1 lần (xóa ngay khi đổi sang JWT thành công)
 * - Mỗi tài khoản chỉ giữ tối đa 1 mã đang hoạt động tại cùng thời điểm
 */
@Service
public class StationAuthCodeService {

    public static final int CODE_TTL_SECONDS = 120;

    public record StationCodeResponse(
            String code,
            String formattedCode,
            int expiresInSeconds,
            Instant expiresAt
    ) {}

    private record CodeEntry(Long userId, String email, Instant expiresAt) {}

    private final SecureRandom secureRandom = new SecureRandom();
    private final Map<String, CodeEntry> activeCodes = new ConcurrentHashMap<>();
    private final AccessService accessService;
    private final UserRepository userRepository;

    public StationAuthCodeService(AccessService accessService, UserRepository userRepository) {
        this.accessService = accessService;
        this.userRepository = userRepository;
    }

    @Transactional(readOnly = true)
    public StationCodeResponse issueCodeForCurrentUser() {
        User currentUser = accessService.currentUser();
        Instant now = Instant.now();
        purgeExpired(now);

        // Hủy mã cũ chưa sử dụng của cùng user để mỗi tài khoản chỉ có 1 mã đang sống
        activeCodes.entrySet().removeIf(e -> Objects.equals(e.getValue().userId(), currentUser.getId()));

        String code;
        int attempts = 0;
        do {
            code = String.format("%06d", secureRandom.nextInt(1_000_000));
            attempts++;
        } while (activeCodes.containsKey(code) && attempts < 20);

        Instant expiresAt = now.plus(Duration.ofSeconds(CODE_TTL_SECONDS));
        activeCodes.put(code, new CodeEntry(currentUser.getId(), currentUser.getEmail(), expiresAt));

        String formatted = code.substring(0, 3) + " " + code.substring(3);
        return new StationCodeResponse(code, formatted, CODE_TTL_SECONDS, expiresAt);
    }

    @Transactional(readOnly = true)
    public User consumeCode(String rawCode) {
        if (rawCode == null || rawCode.isBlank()) {
            throw new IllegalArgumentException("Vui lòng nhập mã kết nối 6 chữ số từ Web");
        }
        String normalized = rawCode.replaceAll("[^0-9]", "");
        if (normalized.length() != 6) {
            throw new IllegalArgumentException("Mã kết nối phải gồm đúng 6 chữ số");
        }

        Instant now = Instant.now();
        purgeExpired(now);

        // Xóa nguyên tử ngay khi đọc -> đảm bảo chỉ dùng đúng 1 lần duy nhất
        CodeEntry entry = activeCodes.remove(normalized);
        if (entry == null || now.isAfter(entry.expiresAt())) {
            throw new IllegalArgumentException("Mã kết nối không đúng hoặc đã hết hạn (hiệu lực 2 phút). Hãy tạo mã mới trên Web!");
        }

        User user = userRepository.findById(entry.userId())
                .orElseThrow(() -> new IllegalArgumentException("Tài khoản không còn tồn tại"));
        if (user.getRole() == null || !user.getRole().isActive()) {
            throw new AccessDeniedException("Tài khoản không có vai trò hoạt động");
        }
        return user;
    }

    private void purgeExpired(Instant now) {
        activeCodes.entrySet().removeIf(e -> now.isAfter(e.getValue().expiresAt()));
    }
}
