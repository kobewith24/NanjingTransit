package cn.njtransit;

import java.time.Clock;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;

@org.springframework.scheduling.annotation.EnableScheduling
@SpringBootApplication
public class Application {
    public static void main(String[] args) {
        SpringApplication.run(Application.class, args);
    }

    @Bean
    Clock clock(@org.springframework.beans.factory.annotation.Value("${transit.demo:false}") boolean demo) {
        return demo ? Clock.fixed(java.time.Instant.parse("2026-12-07T00:00:00Z"),Planner.ZONE) : Clock.systemUTC();
    }
}