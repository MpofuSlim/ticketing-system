package com.innbucks.userservice.repository;

import com.innbucks.userservice.entity.Otp;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.Optional;

public interface OtpRepository extends JpaRepository<Otp, Long> {

    Optional<Otp> findByPhoneNumber(String phoneNumber);

    @Modifying
    @Query("delete from Otp o where o.phoneNumber = :phone")
    int deleteByPhoneNumber(@Param("phone") String phoneNumber);

    @Modifying
    @Query("delete from Otp o where o.phoneNumber = :phone and o.code = :code and o.expiresAt > :now")
    int consume(@Param("phone") String phoneNumber,
                @Param("code") String code,
                @Param("now") Instant now);

    /**
     * One wrong code, counted in ONE statement (TIC-186): concurrent wrong
     * guesses each add one, never read the same count and write it back.
     */
    @Modifying(clearAutomatically = true)
    @Query("update Otp o set o.failedAttempts = o.failedAttempts + 1 where o.phoneNumber = :phone")
    int countFailedAttempt(@Param("phone") String phoneNumber);

    /** Voids the code once it has used up its wrong guesses. */
    @Modifying(clearAutomatically = true)
    @Query("delete from Otp o where o.phoneNumber = :phone and o.failedAttempts >= :max")
    int deleteIfFailedAtLeast(@Param("phone") String phoneNumber, @Param("max") int max);

    @Modifying
    @Query("delete from Otp o where o.expiresAt < :now")
    int deleteExpired(@Param("now") Instant now);
}
