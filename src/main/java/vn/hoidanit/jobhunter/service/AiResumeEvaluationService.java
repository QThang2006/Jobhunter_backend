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

import java.io.ByteArrayInputStream;
import java.net.URI;
import java.net.URLDecoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.time.Duration;
import java.util.*;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Dịch vụ AI Đánh giá & Chấm điểm mức độ phù hợp của Hồ sơ ứng viên ngành bánh:
 * - Tự động đọc nội dung văn bản thật bên trong tệp CV (.docx / .txt) nếu đính kèm từ URL hợp lệ.
 * - Nếu GEMINI_API_KEY được cấu hình trên môi trường (Render / Local), gọi trực tiếp Google Gemini API kèm nội dung CV.
 * - Nếu chưa cấu hình API Key hoặc mạng/quota gián đoạn, dùng Bộ phân tích chuyên ngành bánh (Bakery Domain Engine)
 *   chấm điểm trung thực theo kỹ năng thực tế trong CV + thư giới thiệu (hồ sơ không liên quan sẽ bị chấm điểm thấp rõ ràng).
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

    private static final List<String> GENERAL_BAKERY_KEYWORDS = List.of(
            "banh", "tiem banh", "bakery", "baker", "pastry", "cake", "patisserie",
            "kem bo", "whipping", "fondant", "gumpaste", "trang tri", "bat hoa",
            "lo nuong", "nuong banh", "nhao bot", "bot mi", "men no", "croissant",
            "bep banh", "phu bep", "bep truong", "f&b", "pha che", "barista",
            "haccp", "ve sinh an toan thuc pham", "airbrush", "phoi mau", "cam hoa"
    );

    @Value("${gemini.api-key:}")
    private String geminiApiKey;

    private final ResumeRepository resumeRepository;
    private final AccessService accessService;
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .followRedirects(HttpClient.Redirect.NORMAL)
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

        String extractedCvText = extractCvTextSafely(resume.getUrl());

        if (geminiApiKey != null && !geminiApiKey.isBlank()) {
            try {
                return evaluateWithGemini(resume, job, extractedCvText);
            } catch (Exception e) {
                System.err.println(">>> [AI Evaluation] Fallback to Bakery Domain Heuristic: " + e.getMessage());
            }
        }
        return evaluateWithBakeryHeuristic(resume, job, extractedCvText);
    }

    private AiEvaluationResult evaluateWithGemini(Resume resume, Job job, String extractedCvText) throws Exception {
        List<String> jobSkills = job != null && job.getSkills() != null
                ? job.getSkills().stream().map(Skill::getName).toList() : List.of();
        String plainJobDesc = job != null && job.getDescription() != null
                ? job.getDescription().replaceAll("<[^>]*>", " ") : "";

        String cvSnippet = extractedCvText.isBlank()
                ? "(Không trích xuất được chữ trực tiếp từ file; hãy đánh giá dựa trên tên tệp và lời giới thiệu)"
                : extractedCvText.substring(0, Math.min(extractedCvText.length(), 4000));

        String prompt = """
                Bạn là chuyên gia tuyển dụng ngành bánh kem & F&B (Sweetybynhi Bakery).
                Hãy chấm điểm TRUNG THỰC mức độ phù hợp của hồ sơ ứng viên. Nếu tệp CV không liên quan đến ngành bánh/F&B hoặc không có kỹ năng khớp, hãy cho điểm thấp (10-35).
                CHỈ trả về đúng 1 JSON object hợp lệ (không bọc markdown):
                {
                  "matchScore": <số nguyên 0..100>,
                  "verdict": "<Rất phù hợp | Khá phù hợp | Cần kiểm tra tay nghề thêm | Chưa phù hợp>",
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
                - Tên tệp CV: %s
                - Nội dung trích xuất từ tệp CV: %s
                """.formatted(
                job != null ? job.getName() : "Thợ làm bánh",
                job != null && job.getLevel() != null ? job.getLevel().name() : "NHÂN VIÊN",
                String.join(", ", jobSkills),
                plainJobDesc.substring(0, Math.min(plainJobDesc.length(), 1200)),
                resume.getUser() != null ? resume.getUser().getName() : "Ứng viên",
                resume.getEmail(),
                resume.getMessage() != null ? resume.getMessage() : "(Chưa ghi lời giới thiệu)",
                extractCleanFileName(resume.getUrl()),
                cvSnippet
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
                parsed.path("matchScore").asInt(50),
                parsed.path("verdict").asText("Cần kiểm tra tay nghề thêm"),
                parsed.path("summary").asText(),
                readStrList(parsed.path("matchedSkills")),
                readStrList(parsed.path("missingSkills")),
                readStrList(parsed.path("strengths")),
                readStrList(parsed.path("suggestedQuestions")),
                "Google Gemini AI"
        );
    }

    private AiEvaluationResult evaluateWithBakeryHeuristic(Resume resume, Job job, String extractedCvText) {
        List<String> requiredSkills = job != null && job.getSkills() != null
                ? job.getSkills().stream().map(Skill::getName).filter(Objects::nonNull).toList()
                : List.of("Nướng bánh cơ bản", "Trang trí kem", "An toàn thực phẩm HACCP");

        String cleanFileName = extractCleanFileName(resume.getUrl());
        String rawCorpus = String.join(" ",
                resume.getMessage() != null ? resume.getMessage() : "",
                extractedCvText != null ? extractedCvText : "",
                cleanFileName,
                resume.getNote() != null ? resume.getNote() : ""
        );
        String normalizedCorpus = normalizeVietnamese(rawCorpus);

        List<String> matched = new ArrayList<>();
        List<String> missing = new ArrayList<>();

        for (String skill : requiredSkills) {
            if (matchesSkill(normalizedCorpus, skill)) {
                matched.add(skill);
            } else {
                missing.add(skill);
            }
        }

        long domainHits = GENERAL_BAKERY_KEYWORDS.stream()
                .filter(normalizedCorpus::contains)
                .count();

        boolean hasIntroMessage = resume.getMessage() != null && resume.getMessage().trim().length() >= 20;
        boolean hasCvFile = resume.getUrl() != null && !resume.getUrl().isBlank();
        boolean hasPhone = resume.getPhone() != null && !resume.getPhone().isBlank();
        boolean readCvContent = extractedCvText != null && !extractedCvText.isBlank();

        // Chấm điểm trung thực theo 100 điểm:
        // - Độ khớp kỹ năng yêu cầu: tối đa 60 điểm
        // - Từ khóa thực tế thuộc ngành bánh/F&B trong CV hoặc lời nhắn: tối đa 24 điểm
        // - Hồ sơ đầy đủ (tệp CV, SĐT, lời giới thiệu): tối đa 16 điểm
        int skillScore = requiredSkills.isEmpty()
                ? (domainHits > 0 ? 35 : 0)
                : (int) Math.round((matched.size() * 60.0) / requiredSkills.size());
        int domainScore = (int) Math.min(24, domainHits * 8);
        int completenessScore = (hasCvFile ? 6 : 0) + (hasPhone ? 4 : 0) + (hasIntroMessage ? 6 : 0);

        int rawScore = skillScore + domainScore + completenessScore;
        if (matched.isEmpty() && domainHits == 0) {
            // Tệp CV / hồ sơ hoàn toàn không đề cập kỹ năng hay kinh nghiệm ngành bánh
            rawScore = Math.min(rawScore, 25);
        }
        int finalScore = Math.min(96, Math.max(10, rawScore));

        String verdict;
        if (finalScore >= 80) {
            verdict = "Rất phù hợp — Nên mời phỏng vấn / thử tay nghề ngay";
        } else if (finalScore >= 60) {
            verdict = "Khá phù hợp — Đạt tiêu chí sơ loại CV";
        } else if (finalScore >= 40) {
            verdict = "Tiềm năng — Cần kiểm tra kỹ tay nghề thực tế tại bếp";
        } else {
            verdict = "Chưa phù hợp — Hồ sơ / tệp CV chưa thể hiện kỹ năng nghề bánh";
        }

        List<String> strengths = new ArrayList<>();
        if (hasCvFile) {
            strengths.add("Hồ sơ có đính kèm tệp (" + cleanFileName + ")"
                    + (readCvContent ? " — đã quét nội dung văn bản bên trong tệp." : "."));
        }
        if (!matched.isEmpty()) {
            strengths.add("Khớp trực tiếp các kỹ năng nghề bánh: " + String.join(", ", matched) + ".");
        } else if (domainHits > 0) {
            strengths.add("Hồ sơ có đề cập bối cảnh làm bánh/F&B nhưng chưa nêu rõ các kỹ năng chuyên sâu của vị trí.");
        } else {
            strengths.add("Cảnh báo: Chưa tìm thấy từ khóa kỹ năng nghề bánh trong tệp CV hoặc lời giới thiệu — HR nên mở file kiểm tra ứng viên có gửi nhầm tài liệu không.");
        }
        if (hasIntroMessage) {
            strengths.add("Ứng viên có viết lời giới thiệu khi nộp hồ sơ.");
        }

        String jobTitle = job != null ? job.getName() : "Thợ làm bánh";
        List<String> questions = List.of(
                matched.isEmpty()
                        ? "Bạn có thể giới thiệu kinh nghiệm thực tế làm bánh/trang trí kem của mình (hiện tệp CV đính kèm chưa nêu rõ phần này)?"
                        : "Khi làm việc ở vị trí '" + jobTitle + "', bạn xử lý thế nào nếu kem whipping/kem bơ bị tách nước hoặc chảy trong ca cao điểm?",
                missing.isEmpty()
                        ? "Bạn có thể chia sẻ quy trình canh nhiệt lò nướng và kiểm soát chất lượng mẻ bánh đồng đều nhất bạn từng làm?"
                        : "Trong CV chưa nêu sâu về '" + missing.get(0) + "', bạn đã từng thực hành kỹ thuật này ở tiệm bánh trước chưa?",
                "Bạn có sẵn sàng luân chuyển linh hoạt giữa Ca Sáng sớm (06:00–14:00) và Ca Chiều (13:00–21:00) dịp lễ không?"
        );

        String summary;
        if (finalScore < 40) {
            summary = String.format(
                    "Hồ sơ ứng viên %s chỉ đạt %d/100 điểm cho vị trí %s (khớp %d/%d kỹ năng). Nội dung CV hiện chưa thể hiện kinh nghiệm nghề bánh — HR nên kiểm tra lại tệp đính kèm trước khi mời phỏng vấn.",
                    resume.getEmail(), finalScore, jobTitle, matched.size(), Math.max(1, requiredSkills.size())
            );
        } else {
            summary = String.format(
                    "Hồ sơ ứng viên %s đạt %d/100 điểm phù hợp cho vị trí %s. Khớp %d/%d kỹ năng trọng tâm của tiệm bánh; đề xuất hẹn phỏng vấn trực tuyến qua Phòng P2P WebRTC hoặc thử tay nghề trực tiếp.",
                    resume.getEmail(), finalScore, jobTitle, matched.size(), Math.max(1, requiredSkills.size())
            );
        }

        return new AiEvaluationResult(
                finalScore, verdict, summary, matched, missing, strengths, questions,
                "JobCake AI Bakery Analyzer"
        );
    }

    private String extractCvTextSafely(String rawUrl) {
        if (rawUrl == null || rawUrl.isBlank()) return "";
        String url = rawUrl.trim();
        if (url.startsWith("{")) {
            try {
                JsonNode node = objectMapper.readTree(url);
                url = node.path("file").asText("");
            } catch (Exception ignored) {
                return "";
            }
        }
        if (!url.startsWith("http://") && !url.startsWith("https://")) {
            return "";
        }
        String lowerUrl = url.toLowerCase(Locale.ROOT);
        if (!lowerUrl.endsWith(".docx") && !lowerUrl.endsWith(".txt")) {
            return "";
        }
        try {
            HttpRequest req = HttpRequest.newBuilder()
                    .uri(URI.create(url))
                    .timeout(Duration.ofSeconds(5))
                    .GET()
                    .build();
            HttpResponse<byte[]> res = httpClient.send(req, HttpResponse.BodyHandlers.ofByteArray());
            if (res.statusCode() >= 400 || res.body() == null || res.body().length == 0 || res.body().length > 5 * 1024 * 1024) {
                return "";
            }
            if (lowerUrl.endsWith(".txt")) {
                return new String(res.body(), StandardCharsets.UTF_8);
            }
            return extractDocxXmlText(res.body());
        } catch (Exception ignored) {
            return "";
        }
    }

    private static String extractDocxXmlText(byte[] docxBytes) {
        StringBuilder sb = new StringBuilder();
        try (ZipInputStream zis = new ZipInputStream(new ByteArrayInputStream(docxBytes))) {
            ZipEntry entry;
            while ((entry = zis.getNextEntry()) != null) {
                if ("word/document.xml".equalsIgnoreCase(entry.getName())) {
                    String xml = new String(zis.readAllBytes(), StandardCharsets.UTF_8);
                    String text = xml
                            .replaceAll("</w:p>", "\n")
                            .replaceAll("<[^>]+>", " ")
                            .replace("&amp;", "&")
                            .replace("&lt;", "<")
                            .replace("&gt;", ">")
                            .replace("&quot;", "\"")
                            .replaceAll("\\s+", " ")
                            .trim();
                    sb.append(text);
                    break;
                }
            }
        } catch (Exception ignored) {
            // ignore corrupted archive
        }
        return sb.toString();
    }

    private static boolean matchesSkill(String normalizedCorpus, String skill) {
        String normSkill = normalizeVietnamese(skill);
        if (normSkill.isBlank()) return false;
        if (normalizedCorpus.contains(normSkill)) return true;

        // Tách các cụm phụ trong tên kỹ năng như "Tạo hình Fondant & Gumpaste" hoặc "Phun màu & Tạo hiệu ứng (Airbrushing)"
        String[] parts = normSkill.split("[&,/()]");
        for (String p : parts) {
            String token = p.trim();
            if (token.length() >= 5 && normalizedCorpus.contains(token)) {
                return true;
            }
        }
        return hasRelatedBakeryKeyword(normalizedCorpus, normSkill);
    }

    private static boolean hasRelatedBakeryKeyword(String corpus, String skillNorm) {
        if (skillNorm.contains("kem") && (corpus.contains("kem bo") || corpus.contains("whipping") || corpus.contains("buttercream") || corpus.contains("bat hoa"))) return true;
        if (skillNorm.contains("fondant") && (corpus.contains("fondant") || corpus.contains("gumpaste") || corpus.contains("banh tao hinh"))) return true;
        if (skillNorm.contains("nuong") && (corpus.contains("lo nuong") || corpus.contains("nuong banh") || corpus.contains("baking") || corpus.contains("oven"))) return true;
        if (skillNorm.contains("airbrush") && (corpus.contains("airbrush") || corpus.contains("phun mau"))) return true;
        if (skillNorm.contains("phoi mau") && (corpus.contains("phoi mau") || corpus.contains("pha mau"))) return true;
        if (skillNorm.contains("cam hoa") && (corpus.contains("cam hoa") || corpus.contains("hoa kem") || corpus.contains("bat hoa"))) return true;
        return false;
    }

    private static String normalizeVietnamese(String input) {
        if (input == null) return "";
        String lower = input.toLowerCase(Locale.ROOT).replace('đ', 'd');
        String decomposed = Normalizer.normalize(lower, Normalizer.Form.NFD);
        return decomposed.replaceAll("\\p{InCombiningDiacriticalMarks}+", "")
                .replaceAll("\\s+", " ")
                .trim();
    }

    private static String extractCleanFileName(String url) {
        if (url == null || url.isBlank()) return "CV";
        String raw = url.trim();
        if (raw.startsWith("{")) {
            try {
                raw = new ObjectMapper().readTree(raw).path("file").asText(raw);
            } catch (Exception ignored) {
                // keep raw
            }
        }
        int idx = raw.lastIndexOf('/');
        String name = idx >= 0 && idx < raw.length() - 1 ? raw.substring(idx + 1) : raw;
        try {
            name = URLDecoder.decode(name, StandardCharsets.UTF_8);
        } catch (Exception ignored) {
            // keep raw name
        }
        return name.replaceFirst("^[0-9a-fA-F-]{36}-", "");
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
