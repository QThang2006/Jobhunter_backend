package vn.hoidanit.jobhunter.controller;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import vn.hoidanit.jobhunter.service.AiResumeEvaluationService;
import vn.hoidanit.jobhunter.util.annotation.ApiMessage;

@RestController
@RequestMapping("/api/v1/ai")
public class AiEvaluationController {

    private final AiResumeEvaluationService aiService;

    public AiEvaluationController(AiResumeEvaluationService aiService) {
        this.aiService = aiService;
    }

    @PostMapping("/evaluate-resume/{resumeId}")
    @ApiMessage("AI phân tích và chấm điểm hồ sơ ứng viên thành công")
    public ResponseEntity<AiResumeEvaluationService.AiEvaluationResult> evaluateResume(
            @PathVariable("resumeId") Long resumeId
    ) {
        return ResponseEntity.ok(aiService.evaluateResume(resumeId));
    }
}
