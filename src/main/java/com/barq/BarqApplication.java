package com.barq;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@EnableScheduling
public class BarqApplication {
    public static void main(String[] args) {
        SpringApplication.run(BarqApplication.class, args);
    }
}
