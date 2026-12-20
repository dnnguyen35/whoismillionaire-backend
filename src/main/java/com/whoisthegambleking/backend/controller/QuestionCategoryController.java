package com.whoisthegambleking.backend.controller;

import com.whoisthegambleking.backend.dto.response.*;
import com.whoisthegambleking.backend.service.QuestionService;
import org.springframework.web.bind.annotation.*;
import java.util.List;

@RestController
@RequestMapping("/api/question-categories")
public class QuestionCategoryController {
    private final QuestionService questions;

    public QuestionCategoryController(QuestionService questions) { this.questions = questions; }

    @GetMapping
    public ApiResponse<List<CategoryResponse>> categories() {
        return ApiResponse.success(questions.categories());
    }
}
