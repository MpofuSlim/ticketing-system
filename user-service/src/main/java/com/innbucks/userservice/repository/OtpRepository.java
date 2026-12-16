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

    /**
     * The right code: deletes the row while the code matches, is live and has
     * fewer than {@link Otp#MAX_FAILED_VERIFICATIONS} wrong guesses counted. The
     * last guard is what makes a code dead once its third miss is counted,
     * whatever is in flight: a miss counted by another transaction holds the
     * row lock until it commits, and this statement then re-reads the row.
     */
    @Modifying
    @Query("delete from Otp o where o.phoneNumber = :phone and o.code = :code and o.expiresAt > :now"
            + " and o.failedAttempts < " + Otp.MAX_FAILED_VERIFICATIONS)
    int consume(@Param("phone") String phoneNumber,
                @Param("code") String code,
                @Param("now") Instant now);

    /**
     * A wrong guess, counted by ONE statement (never a read, an increment in
     * Java and a save: concurrent guesses each read the same count, so a burst
     * got far more than three tries at a 6-digit code). Only a live code that
     * is not yet spent counts, so the count stops at
     * {@link Otp#MAX_FAILED_VERIFICATIONS}. Returns 1 when the guess was counted.
     */
    @Modifying
    @Query("update Otp o set o.failedAttempts = o.failedAttempts + 1 where o.phoneNumber = :phone"
            + " and o.expiresAt > :now and o.failedAttempts < " + Otp.MAX_FAILED_VERIFICATIONS)
    int countWrongGuess(@Param("phone") String phoneNumber, @Param("now") Instant now);

    /**
     * Deletes the code once {@link Otp#MAX_FAILED_VERIFICATIONS} wrong guesses
     * are counted. Run in the transaction that counted the last one, so a spent
     * row is never seen by anyone else.
     */
    @Modifying
    @Query("delete from Otp o where o.phoneNumber = :phone and o.failedAttempts >= " + Otp.MAX_FAILED_VERIFICATIONS)
    int deleteSpent(@Param("phone") String phoneNumber);

    @Modifying
    @Query("delete from Otp o where o.expiresAt < :now")
    int deleteExpired(@Param("now") Instant now);
}
