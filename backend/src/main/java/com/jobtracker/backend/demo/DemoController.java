package com.jobtracker.backend.demo;

import com.jobtracker.backend.api.response.ApiResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.CrossOrigin;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

@RestController
@RequestMapping("/api/demo")
@RequiredArgsConstructor
@CrossOrigin(origins = "*")
public class DemoController {

    private final DemoDataService demoDataService;

    @PostMapping("/seed")
    public ResponseEntity<ApiResponse<Map<String, Integer>>> seed() {
        int created = demoDataService.seedIfEmpty();
        if (created == 0) {
            return ResponseEntity.ok(ApiResponse.success(
                    "Sample data not loaded: you already have applications.", Map.of("created", 0)));
        }
        return ResponseEntity.ok(ApiResponse.success(
                "Loaded " + created + " sample applications.", Map.of("created", created)));
    }
}
