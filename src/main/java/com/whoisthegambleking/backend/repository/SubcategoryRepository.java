package com.whoisthegambleking.backend.repository;

import com.whoisthegambleking.backend.entity.Subcategory;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.List;
import java.util.Optional;

public interface SubcategoryRepository extends JpaRepository<Subcategory, Long> {
    Optional<Subcategory> findByCategoryIdAndCode(Long categoryId, String code);
    @Override @EntityGraph(attributePaths = "category")
    List<Subcategory> findAll();
}
