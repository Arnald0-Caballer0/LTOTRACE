package com.arnaldo.tesis;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@EnableScheduling   // sincronización periódica del contador de usos con la TS4300
public class AtopaApplication {
    public static void main(String[] args) {
        SpringApplication.run(AtopaApplication.class, args);
    }
}
