package com.carhealth.api.repository;

import com.carhealth.api.domain.AuthEvent;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface AuthEventRepository extends JpaRepository<AuthEvent, Long> {

    List<AuthEvent> findByEmailOrderByIdAsc(String email);
}
