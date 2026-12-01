package com.signoff.sut;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;

import java.time.Clock;

/**
 * "Acme Order-to-Cash": a deliberately small API that plays the role of the
 * enterprise system being accepted. It can switch on seeded bugs (real defects)
 * and injected faults (environment problems) so SignOff has something to judge.
 */
@SpringBootApplication
public class SutApplication {

    public static void main(String[] args) {
        SpringApplication.run(SutApplication.class, args);
    }

    /** One clock for the whole app so tests could pin time if they needed to. */
    @Bean
    public Clock clock() {
        return Clock.systemUTC();
    }
}
