package com.whoisthegambleking.backend.repository;

import com.whoisthegambleking.backend.entity.Account;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;
import java.util.UUID;

public interface AccountRepository extends JpaRepository<Account, UUID> {
    Optional<Account> findBySignupId(UUID signupId);

    Optional<Account> findByEmail(String email);
}
