package com.whoisthegambleking.backend.dto.response;

import java.util.List;

public record CategoryResponse(long id, String code, List<SubcategoryResponse> subcategories) {
    public record SubcategoryResponse(long id, String code) {}
}
