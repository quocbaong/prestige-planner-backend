package com.prestigeplanner.marketplace.config;

import com.prestigeplanner.marketplace.repository.ServiceBookingRepository;
import com.prestigeplanner.marketplace.repository.ServicePackageRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.CommandLineRunner;
import org.springframework.stereotype.Component;

@Slf4j
@Component
@RequiredArgsConstructor
public class DataInitializer implements CommandLineRunner {

    private final ServicePackageRepository serviceRepository;
    private final ServiceBookingRepository bookingRepository;

    @Override
    public void run(String... args) {
        log.info("Marketplace database initialization complete (clean slate, mock seeding disabled).");
    }
}
