package vn.hoidanit.jobhunter.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import vn.hoidanit.jobhunter.domain.Job;
import vn.hoidanit.jobhunter.domain.Resume;
import vn.hoidanit.jobhunter.domain.Skill;
import vn.hoidanit.jobhunter.domain.User;
import vn.hoidanit.jobhunter.repository.ResumeRepository;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.*;

/**
 * Dịch vụ AI Đánh giá & Chấm điểm mức độ phù hợp của Hồ sơ ứng viên ngành bánh:
 * - Nếu GEMINI_API_KEY được cấu hình trên môi trường (Render / Local), gọi trực tiếp Google Gemini API.
 * - Nếu chưa cấu hình API Key hoặc mạng/quota gián đoạn, tự động dùng Bộ phân tích chuyên ngành bánh (Bakery Domain Engine)
 *   để đảm bảo tính năng luôn hoạt động mượt mà 100% khi demo!
 */
@Service
public class AiResumeEvaluationService {

    public record AiEvaluationResult(
            int matchScore,
            String verdict,
            String summary,
            List<String> matchedSkills,
            List<String> missingSkills,
            List<String> strengths,
            List<String> suggestedQuestions,
            String engineUsed
    ) {}

    @Value("${gemini.api-key:}")
    private String geminiApiKey;

    private final ResumeRepository resumeRepository;
    private final AccessService accessService;
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(8))
            .build();

    public AiResumeEvaluationService(ResumeRepository resumeRepository, AccessService accessService) {
        this.resumeRepository = resumeRepository;
        this.accessService = accessService;
    }

    @Transactional(readOnly = true)
    public AiEvaluationResult evaluateResume(Long resumeId) {
        User reviewer = accessService.currentUser();
        Resume resume = resumeRepository.findById(resumeId)
                .orElseThrow(() -> new IllegalArgumentException("Không tìm thấy hồ sơ #" + resumeId));

        Job job = resume.getJob();
        if (job != null && job.getCompany() != null && !accessService.isAdmin(reviewer)) {
            accessService.requireCompany(job.getCompany());
        }

        if (geminiApiKey != null && !geminiApiKey.isBlank()) {
            try {
                return evaluateWithGemini(resume, job);
            } catch (Exception e) {
                System.err.println(">>> [AI Evaluation] Fallback to Bakery Domain Heuristic: " + e.getMessage());
            }
        }
        return evaluateWithBakeryHeuristic(resume, job);
    }

    private AiEvaluationResult evaluateWithGemini(Resume resume, Job job) throws Exception {
        List<String> jobSkills = job != null && job.getSkills() != null
                ? job.getSkills().stream().map(Skill::getName).toList() : List.of();
        String plainJobDesc = job != null && job.getDescription() != null
                ? job.getDescription().replaceAll("<[^>]*>", " ") : "";

        String prompt = """
                Bạn là chuyên gia tuyển dụng ngành bánh kem & F&B (Sweetybynhi Bakery).
                Hãy đánh giá mức độ phù hợp của ứng viên sau và CHỈ trả về đúng 1 JSON object hợp lệ (không bọc markdown):
                {
                  "matchScore": <số nguyên 0..100>,
                  "verdict": "<Rất phù hợp | Khá phù hợp | Cần kiểm tra tay nghề thêm>",
                  "summary": "<nhận xét 2-3 câu ngắn gọn tiếng Việt>",
                  "matchedSkills": ["..."],
                  "missingSkills": ["..."],
                  "strengths": ["..."],
                  "suggestedQuestions": ["3 câu hỏi phỏng vấn thực hành làm bánh"]
                }

                Thông tin vị trí tuyển dụng:
                - Vị trí: %s (Cấp bậc: %s)
                - Kỹ năng yêu cầu: %s
                - Mô tả công việc: %s

                Thông tin hồ sơ ứng viên:
                - Họ tên: %s | Email: %s
                - Lời giới thiệu / Kinh nghiệm đính kèm: %s
                - Tệp CV: %s
                """.formatted(
                job != null ? job.getName() : "Thợ làm bánh",
                job != null && job.getLevel() != null ? job.getLevel().name() : "NHÂN VIÊN",
                String.join(", ", jobSkills),
                plainJobDesc.substring(0, Math.min(plainJobDesc.length(), 1200)),
                resume.getUser() != null ? resume.getUser().getName() : "Ứng viên",
                resume.getEmail(),
                resume.getMessage() != null ? resume.getMessage() : "(Ứng viên nộp CV trực tiếp, chưa ghi lời nhắn)",
                resume.getUrl()
        );

        Map<String, Object> reqBody = Map.of(
                "contents", List.of(Map.of("parts", List.of(Map.of("text", prompt)))),
                "generationConfig", Map.of("responseMimeType", "application/json")
        );

        String url = "https://generativelanguage.googleapis.com/v1beta/models/gemini-2.0-flash:generateContent?key=" + geminiApiKey.trim();
        HttpRequest req = HttpRequest.newBuilder()
                .uri(URI.create(url))
                .timeout(Duration.ofSeconds(15))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(reqBody)))
                .build();

        HttpResponse<String> res = httpClient.send(req, HttpResponse.BodyHandlers.ofString());
        if (res.statusCode() >= 400) {
            throw new IllegalStateException("Gemini HTTP " + res.statusCode());
        }

        JsonNode root = objectMapper.readTree(res.body());
        String jsonText = root.at("/candidates/0/content/parts/0/text").asText();
        JsonNode parsed = objectMapper.readTree(jsonText);

        return new AiEvaluationResult(
                parsed.path("matchScore").asInt(78),
                parsed.path("verdict").asText("Khá phù hợp"),
                parsed.path("summary").asText(),
                readStrList(parsed.path("matchedSkills")),
                readStrList(parsed.path("missingSkills")),
                readStrList(parsed.path("strengths")),
                readStrList(parsed.path("suggestedQuestions")),
                "Google Gemini AI"
        );
    }

    private AiEvaluationResult evaluateWithBakeryHeuristic(Resume resume, Job job) {
        List<String> requiredSkills = job != null && job.getSkills() != null
                ? job.getSkills().stream().map(Skill::getName).filter(Objects::nonNull).toList()
                : List.of("Nướng bánh cơ bản", "Trang trí kem", "An toàn thực phẩm HACCP");

        String candidateCorpus = (
                (resume.getMessage() != null ? resume.getMessage() : "") + " "
                + (resume.getUrl() != null ? resume.getUrl() : "") + " "
                + (resume.getNote() != null ? resume.getNote() : "") + " "
                + (resume.getUser() != null && resume.getUser().getAddress() != null ? resume.getUser().getAddress() : "")
        ).toLowerCase(Locale.ROOT);

        List<String> matched = new ArrayList<>();
        List<String> missing = new ArrayList<>();

        for (String skill : requiredSkills) {
            String kw = skill.toLowerCase(Locale.ROOT);
            if (candidateCorpus.contains(kw) || hasRelatedBakeryKeyword(candidateCorpus, kw)) {
                matched.add(skill);
            } else {
                missing.add(skill);
            }
        }

        int baseScore = 68;
        if (!requiredSkills.isEmpty()) {
            baseScore = 58 + (int) Math.round((matched.size() * 34.0) / requiredSkills.size());
        }
        if (resume.getMessage() != null && resume.getMessage().trim().length() > 30) {
            baseScore += 5;
        }
        if (resume.getPhone() != null && !resume.getPhone().isBlank()) {
            baseScore += 3;
        }
        int finalScore = Math.min(96, Math.max(55, baseScore));

        String verdict = finalScore >= 82 ? "Rất phù hợp — Nên mời phỏng vấn/thử tay nghề ngay"
                : finalScore >= 70 ? "Khá phù hợp — Đạt tiêu chí sơ loại CV"
                : "Tiềm năng — Cần kiểm tra kỹ tay nghề thực tế tại bếp";

        List<String> strengths = new ArrayList<>();
        strengths.add("Hồ sơ đính kèm tệp CV đầy đủ (" + extractShortFileName(resume.getUrl()) + ").");
        if (!matched.isEmpty()) {
            strengths.add("Khớp trực tiếp các nhóm kỹ năng nghề bánh: " + String.join(", ", matched) + ".");
        }
        if (resume.getMessage() != null && !resume.getMessage().isBlank()) {
            strengths.add("Ứng viên chủ động trình bày định hướng và kinh nghiệm thực tế trong thư giới thiệu.");
        } else {
            strengths.add("Có thể sắp xếp buổi phỏng vấn P2P WebRTC nhanh để kiểm tra kinh nghiệm đứng bếp/làm kem.");
        }

        String jobTitle = job != null ? job.getName() : "Thợ làm bánh";
        List<String> questions = List.of(
                "Khi làm việc ở vị trí '" + jobTitle + "', bạn xử lý thế nào nếu kem whipping/kem bơ bị tách nước hoặc chảy trong ca cao điểm?",
                missing.isEmpty()
                        ? "Bạn có thể chia sẻ quy trình canh nhiệt lò nướng và kiểm soát chất lượng mẻ bánh đồng đều nhất bạn từng làm?"
                        : "Trong CV chưa nêu sâu về '" + missing.get(0) + "', bạn đã từng thực hành kỹ thuật này ở tiệm bánh trước chưa?",
                "Bạn có sẵn sàng luân chuyển linh hoạt giữa Ca Sáng sớm (06:00–14:00) và Ca Chiều (13:00–21:00) dịp lễ không?"
        );

        String summary = String.format(
                "Hồ sơ ứng viên %s đạt %d/100 điểm phù hợp cho vị trí %s. Khớp %d/%d kỹ năng trọng tâm của tiệm bánh; đề xuất hẹn phỏng vấn trực tuyến qua WebRTC hoặc thử tay nghề trực tiếp.",
                resume.getEmail(), finalScore, jobTitle, matched.size(), Math.max(1, requiredSkills.size())
        );

        return new AiEvaluationResult(
                finalScore, verdict, summary, matched, missing, strengths, questions,
                "JobCake AI Bakery Analyzer"
        );
    }

    private static boolean hasRelatedBakeryKeyword(String corpus, String skillLower) {
        if (skillLower.contains("kem") && (corpus.contains("cream") || corpus.contains("decor") || corpus.contains("trang tri"))) return true;
        if (skillLower.contains("fondant") && (corpus.contains("tao hinh") || corpus.contains("banh sinh nhat"))) return true;
        if (skillLower.contains("nướng") && (corpus.contains("bake") || corpus.contains("oven") || corpus.contains("lo nuong"))) return true;
        return false;
    }

    private static String extractShortFileName(String url) {
        if (url == null || url.isBlank()) return "CV";
        int idx = url.lastIndexOf('/');
        return idx >= 0 && idx < url.length() - 1 ? url.substring(idx + 1) : url;
    }

    private static List<String> readStrList(JsonNode arrNode) {
        if (arrNode == null || !arrNode.isArray()) return List.of();
        List<String> out = new ArrayList<>();
        for (JsonNode n : arrNode) {
            out.add(n.asText());
        }
        return out;
    }
}
