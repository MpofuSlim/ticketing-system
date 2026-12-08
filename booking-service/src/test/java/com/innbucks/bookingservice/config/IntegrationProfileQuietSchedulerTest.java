package com.innbucks.bookingservice.config;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider;
import org.springframework.core.env.PropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.type.filter.AnnotationTypeFilter;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.lang.reflect.Method;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * No interval job may tick during an integration test (TIC-170).
 *
 * <p>Every IT context runs its own one-thread scheduler. A {@code fixedDelay}
 * job with no initial delay ticks as the context starts, inside whichever test
 * runs first; a job on a short delay ticks again during later ones. Such a tick
 * added a statement to {@code LazyAssociationsPostgresIT}'s counts (the expiry
 * sweep's candidate query, extend-hold 5 instead of 4), and, by calling a
 * mocked client while a test was stubbing it, took the stub from
 * {@code BookingPromoCodePostgresIT} (its ownership lookup answered null: 403).
 *
 * <p>So under the {@code it} profile every such job's first tick, and every
 * tick after it, must be at least an hour away. A new job with a fixed delay or
 * rate needs an {@code initialDelayString} property, set in
 * {@code application-it.yaml}. Tests that want a job call it directly.
 */
class IntegrationProfileQuietSchedulerTest {

    private static final Duration AT_LEAST = Duration.ofHours(1);

    @Test
    void everyIntervalJob_isKeptOutOfTheItProfilesTestRun() throws Exception {
        StandardEnvironment env = new StandardEnvironment();
        YamlPropertySourceLoader loader = new YamlPropertySourceLoader();
        for (PropertySource<?> source : loader.load("it", new ClassPathResource("application-it.yaml"))) {
            env.getPropertySources().addLast(source);
        }
        for (PropertySource<?> source : loader.load("main", new ClassPathResource("application.yaml"))) {
            env.getPropertySources().addLast(source);
        }

        ClassPathScanningCandidateComponentProvider scanner = new ClassPathScanningCandidateComponentProvider(false);
        scanner.addIncludeFilter(new AnnotationTypeFilter(Component.class));
        List<String> jobs = new ArrayList<>();
        List<String> problems = new ArrayList<>();
        for (BeanDefinition bean : scanner.findCandidateComponents("com.innbucks.bookingservice")) {
            Class<?> type = Class.forName(bean.getBeanClassName());
            for (Method method : type.getDeclaredMethods()) {
                Scheduled scheduled = method.getAnnotation(Scheduled.class);
                if (scheduled == null || !scheduled.cron().isEmpty()) {
                    continue;
                }
                String job = type.getSimpleName() + "." + method.getName();
                jobs.add(job);
                long period = millis(env, scheduled.fixedDelayString(), scheduled.fixedDelay());
                if (period < 0) {
                    period = millis(env, scheduled.fixedRateString(), scheduled.fixedRate());
                }
                // An unset initial delay (-1) means the first tick comes at once.
                long first = Math.max(0, millis(env, scheduled.initialDelayString(), scheduled.initialDelay()));
                if (first < AT_LEAST.toMillis()) {
                    problems.add(job + " first ticks after " + first + " ms");
                }
                if (period < AT_LEAST.toMillis()) {
                    problems.add(job + " ticks every " + period + " ms");
                }
            }
        }

        assertThat(jobs).as("the interval jobs this test looks at")
                .contains("BookingExpirationService.expirePending", "QueueAdmissionJob.advance",
                        "EventCancellationService.sweep");
        assertThat(problems).as("interval jobs that would tick during an IT").isEmpty();
    }

    /** The annotation's value in ms: the string form resolved against the profile, else the number. */
    private static long millis(StandardEnvironment env, String text, long number) {
        if (text.isEmpty()) {
            return number; // -1 when unset
        }
        String resolved = env.resolveRequiredPlaceholders(text).trim();
        return resolved.startsWith("P") ? Duration.parse(resolved).toMillis() : Long.parseLong(resolved);
    }
}
