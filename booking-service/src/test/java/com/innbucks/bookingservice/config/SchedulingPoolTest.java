package com.innbucks.bookingservice.config;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.task.TaskSchedulingAutoConfiguration;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.type.filter.AnnotationTypeFilter;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.stereotype.Component;

import java.util.Arrays;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Every {@code @Scheduled} job has a thread of its own. Boot's default is one
 * thread for all of them: a reminder run, which sends its messages one after
 * another, then keeps the expiry sweep and the on-sale queue's admissions
 * waiting until it is done.
 *
 * <p>Counts the jobs in the compiled classes and reads the size off the
 * scheduler Boot builds from this module's REAL application.yaml.
 */
class SchedulingPoolTest {

    @Configuration
    @EnableScheduling
    static class SchedulingOn {
    }

    @Test
    void everyScheduledJobHasAThread() throws Exception {
        long jobs = scheduledMethodCount();
        assertThat(jobs).as("scheduled methods found: the scan itself must not be empty").isGreaterThanOrEqualTo(10);

        new ApplicationContextRunner()
                .withInitializer(new ConfigDataApplicationContextInitializer())
                .withConfiguration(AutoConfigurations.of(TaskSchedulingAutoConfiguration.class))
                .withUserConfiguration(SchedulingOn.class)
                .run(context -> assertThat((long) context.getBean(ThreadPoolTaskScheduler.class)
                        .getScheduledThreadPoolExecutor().getCorePoolSize())
                        .as("one thread per @Scheduled method: raise spring.task.scheduling.pool.size with a new job")
                        .isGreaterThanOrEqualTo(jobs));
    }

    private static long scheduledMethodCount() throws ClassNotFoundException {
        ClassPathScanningCandidateComponentProvider scanner = new ClassPathScanningCandidateComponentProvider(false);
        scanner.addIncludeFilter(new AnnotationTypeFilter(Component.class));
        long count = 0;
        for (BeanDefinition bean : scanner.findCandidateComponents("com.innbucks.bookingservice")) {
            count += Arrays.stream(Class.forName(bean.getBeanClassName()).getDeclaredMethods())
                    .filter(m -> m.isAnnotationPresent(Scheduled.class))
                    .count();
        }
        return count;
    }
}
