package com.example.demo.controller;

import java.net.URI;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.bind.annotation.RequestHeader;

import com.example.demo.MODELS.BranchNamesRequest;
import com.example.demo.MODELS.Client;
import com.example.demo.MODELS.EmailDetails;
import com.example.demo.service.ClientService;
import com.example.demo.service.EmailService;
import com.example.demo.service.PushNotificationService;

import jakarta.validation.Valid;

@RestController
@RequestMapping(value = "/api/clients", produces = MediaType.APPLICATION_JSON_VALUE)
public class ClientController {
    private static final Logger log = LoggerFactory.getLogger(ClientController.class);

    private final ClientService clientService;
    private final PasswordEncoder passwordEncoder;
    private final EmailService emailService;
    private final PushNotificationService pushNotificationService;

    public ClientController(ClientService clientService,
                            PasswordEncoder passwordEncoder,
                            EmailService emailService,
                            PushNotificationService pushNotificationService) {
        this.clientService = clientService;
        this.passwordEncoder = passwordEncoder;
        this.emailService = emailService;
        this.pushNotificationService = pushNotificationService;
    }

    public static class ClientLoginRequest {
        private String username;
        private String password;

        public String getUsername() { return username; }
        public void setUsername(String username) { this.username = username; }
        public String getPassword() { return password; }
        public void setPassword(String password) { this.password = password; }
    }

    public static class ClientResponse {
        private Long id;
        private String clientName;
        private String companyName;
        private String companyCode;
        private String mobileNumber;
        private String emailAddress;
        private String address;
        private String pincode;
        private String city;
        private String state;
        private String country;
        private Integer employeeCount;
        private String registeredDate;
        private String workingHours;
        private String username;
        private String tenantDbName;
        private String provisioningStatus;
        @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
        private Boolean emailSent;

        public static ClientResponse fromEntity(Client c) {
            ClientResponse r = new ClientResponse();
            r.id = c.getId();
            r.clientName = c.getClientName();
            r.companyName = c.getCompanyName();
            r.companyCode = c.getCompanyCode();
            r.mobileNumber = c.getMobileNumber();
            r.emailAddress = c.getEmailAddress();
            r.address = c.getAddress();
            r.pincode = c.getPincode();
            r.city = c.getCity();
            r.state = c.getState();
            r.country = c.getCountry();
            r.employeeCount = c.getEmployeeCount();
            r.registeredDate = c.getRegisteredDate() != null ? c.getRegisteredDate().toString() : null;
            r.workingHours = c.getWorkingHours();
            r.username = c.getUsername();
            r.tenantDbName = c.getTenantDbName();
            r.provisioningStatus = c.getProvisioningStatus();
            return r;
        }

        public Long getId() { return id; }
        public String getClientName() { return clientName; }
        public String getCompanyName() { return companyName; }
        public String getCompanyCode() { return companyCode; }
        public String getMobileNumber() { return mobileNumber; }
        public String getEmailAddress() { return emailAddress; }
        public String getAddress() { return address; }
        public String getPincode() { return pincode; }
        public String getCity() { return city; }
        public String getState() { return state; }
        public String getCountry() { return country; }
        public Integer getEmployeeCount() { return employeeCount; }
        public String getRegisteredDate() { return registeredDate; }
        public String getWorkingHours() { return workingHours; }
        public String getUsername() { return username; }
        public String getTenantDbName() { return tenantDbName; }
        public String getProvisioningStatus() { return provisioningStatus; }
        public Boolean getEmailSent() { return emailSent; }
    }

    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<?> createClient(@Valid @RequestBody Client client) {
        if (client.getUsername() == null || client.getUsername().isBlank()) {
            return ResponseEntity.badRequest().build();
        }
        if (client.getPassword() == null || client.getPassword().isBlank()) {
            String generated = java.util.UUID.randomUUID().toString().substring(0, 8);
            client.setPassword(generated);
        }

        String plainPassword = client.getPassword();
        client.setPassword(passwordEncoder.encode(plainPassword));

        Client saved;
        try {
            saved = clientService.createClient(client);
        } catch (IllegalStateException e) {
            return ResponseEntity.status(409).body(Map.of("message", e.getMessage()));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("message", e.getMessage()));
        }

        EmailDetails emailDetails = new EmailDetails();
        emailDetails.setSender("wingrootechnologies@gmail.com");
        emailDetails.setReceiver(saved.getEmailAddress());
        emailDetails.setSubject("Client Account Created");

        String message = String.format(
                "Dear %s,\n\n" +
                        "Your client account has been created.\n\n" +
                        "Login Credentials:\n" +
                        "Username: %s\n" +
                        "Password: %s\n\n" +
                        "Your Company Code: %s\n\n" +
                        "Please change your password after first login.\n\n" +
                        "Regards,\nAdmin",
                saved.getClientName(),
                saved.getUsername(),
                plainPassword,
                saved.getCompanyCode()
        );
        emailDetails.setMessage(message);
        ClientResponse response = ClientResponse.fromEntity(saved);
        try {
            emailService.sendEmail(emailDetails);
            response.emailSent = true;
        } catch (Exception mailEx) {
            log.warn("Client credential email failed for clientId={}", saved.getId(), mailEx);
            response.emailSent = false;
        }

        return ResponseEntity.created(URI.create("/api/clients/" + saved.getId()))
                .body(response);
    }

    @PostMapping(path = "/login",
            consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ClientResponse> login(@RequestBody ClientLoginRequest req,
                                                @RequestHeader(value = "X-Login-Trace-Id", required = false) String incomingTraceId) {
        long totalStart = System.nanoTime();
        String traceId = incomingTraceId != null && !incomingTraceId.isBlank()
                ? incomingTraceId.trim()
                : java.util.UUID.randomUUID().toString().substring(0, 8);
        String username = req.getUsername() != null ? req.getUsername().trim() : null;
        log.info("client-login-timing traceId={} event=request-entry username={}", traceId, maskLogin(username));

        if (username == null || username.isBlank()
                || req.getPassword() == null || req.getPassword().isBlank()) {
            log.info("client-login-timing traceId={} event=validation-failed totalMs={}", traceId, elapsedMs(totalStart));
            return ResponseEntity.badRequest().build();
        }

        long lookupStart = System.nanoTime();
        Optional<Client> clientOpt = clientService.findLoginClient(username);
        log.info("client-login-timing traceId={} event=db-lookup-done found={} lookupMs={}",
                traceId, clientOpt.isPresent(), elapsedMs(lookupStart));
        if (clientOpt.isEmpty()) {
            log.info("client-login-timing traceId={} event=not-found totalMs={}", traceId, elapsedMs(totalStart));
            return ResponseEntity.status(401).build();
        }

        Client client = clientOpt.get();
        String storedPassword = client.getPassword();
        long passwordStart = System.nanoTime();
        boolean hashMatch = storedPassword != null && passwordEncoder.matches(req.getPassword(), storedPassword);
        boolean plainMatch = storedPassword != null && req.getPassword().equals(storedPassword);
        log.info("client-login-timing traceId={} event=password-check-done hashMatch={} plainMatch={} passwordMs={}",
                traceId, hashMatch, plainMatch, elapsedMs(passwordStart));

        if (!hashMatch && !plainMatch) {
            log.info("client-login-timing traceId={} event=invalid-password totalMs={}", traceId, elapsedMs(totalStart));
            return ResponseEntity.status(401).build();
        }

        if (plainMatch) {
            long rehashStart = System.nanoTime();
            client.setPassword(passwordEncoder.encode(req.getPassword()));
            clientService.save(client);
            log.info("client-login-timing traceId={} event=plain-password-rehash-done rehashSaveMs={}",
                    traceId, elapsedMs(rehashStart));
        }

        long responseStart = System.nanoTime();
        ClientResponse response = ClientResponse.fromEntity(client);
        log.info("client-login-timing traceId={} event=response-created responseMs={} totalMs={} clientId={}",
                traceId, elapsedMs(responseStart), elapsedMs(totalStart), client.getId());
        return ResponseEntity.ok(response);
    }

    private static long elapsedMs(long startNanos) {
        return java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos);
    }

    private static String maskLogin(String value) {
        if (value == null || value.isBlank()) {
            return "";
        }
        String trimmed = value.trim();
        if (trimmed.length() <= 2) {
            return "**";
        }
        return trimmed.charAt(0) + "***" + trimmed.charAt(trimmed.length() - 1);
    }

    @GetMapping(path = "", consumes = MediaType.ALL_VALUE)
    public ResponseEntity<List<ClientResponse>> getAll() {
        List<ClientResponse> list = clientService.listAll().stream()
                .map(ClientResponse::fromEntity)
                .toList();
        return ResponseEntity.ok(list);
    }

    @GetMapping(path = "/{id:\\d+}", consumes = MediaType.ALL_VALUE)
    public ResponseEntity<ClientResponse> getById(@PathVariable Long id) {
        return clientService.getById(id)
                .map(ClientResponse::fromEntity)
                .map(ResponseEntity::ok)
                .orElse(ResponseEntity.notFound().build());
    }

    @PutMapping(path = "/{id:\\d+}", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<?> updateClient(@PathVariable Long id, @Valid @RequestBody Client client) {
        try {
            if (client.getPassword() != null && !client.getPassword().isBlank()
                    && !isBCryptHash(client.getPassword())) {
                client.setPassword(passwordEncoder.encode(client.getPassword().trim()));
            }
            Client updated = clientService.update(id, client);
            return ResponseEntity.ok(ClientResponse.fromEntity(updated));
        } catch (IllegalStateException e) {
            return ResponseEntity.status(409).body(Map.of("message", e.getMessage()));
        } catch (RuntimeException e) {
            return ResponseEntity.notFound().build();
        }
    }

    @PostMapping(path = "/{id:\\d+}/tenant-provision/retry", consumes = MediaType.ALL_VALUE)
    public ResponseEntity<?> retryTenantProvisioning(@PathVariable Long id) {
        try {
            Client updated = clientService.retryTenantProvisioning(id);
            return ResponseEntity.ok(ClientResponse.fromEntity(updated));
        } catch (RuntimeException e) {
            return ResponseEntity.status(404).body(Map.of("message", "Client not found"));
        }
    }

    @GetMapping(path = "/{id:\\d+}/tenant-health", consumes = MediaType.ALL_VALUE)
    public ResponseEntity<Map<String, Object>> getTenantHealth(@PathVariable Long id) {
        Map<String, Object> response = new HashMap<>();
        response.put("clientId", id);
        try {
            boolean healthy = clientService.isTenantHealthy(id);
            response.put("healthy", healthy);
            response.put("status", healthy ? "ACTIVE" : "UNHEALTHY");
            return ResponseEntity.ok(response);
        } catch (RuntimeException e) {
            response.put("healthy", false);
            response.put("status", "NOT_FOUND");
            response.put("message", "Client not found");
            return ResponseEntity.status(404).body(response);
        }
    }

    @PostMapping(path = "/{id:\\d+}/push-token", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<?> registerAdminPushToken(
            @PathVariable Long id,
            @RequestBody Map<String, String> payload) {
        String token = payload == null ? null : payload.get("token");
        if (token == null || token.isBlank()) {
            return ResponseEntity.badRequest().body(Map.of("message", "token is required"));
        }
        if (clientService.getById(id).isEmpty()) {
            return ResponseEntity.status(404).body(Map.of("message", "Client not found"));
        }
        pushNotificationService.registerAdminToken(id, token);
        return ResponseEntity.ok(Map.of("message", "Admin push token registered"));
    }

    @DeleteMapping(path = "/{id:\\d+}/push-token", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<?> unregisterAdminPushToken(@PathVariable Long id, @RequestBody Map<String, String> payload) {
        String token = payload == null ? null : payload.get("token");
        if (token == null || token.isBlank()) {
            return ResponseEntity.badRequest().body(Map.of("message", "token is required"));
        }
        pushNotificationService.unregisterAdminToken(id, token);
        return ResponseEntity.noContent().build();
    }

    @DeleteMapping("/{id:\\d+}")
    public ResponseEntity<?> deleteClient(@PathVariable Long id) {
        try {
            clientService.delete(id);
            return ResponseEntity.noContent().build();
        } catch (IllegalArgumentException e) {
            return ResponseEntity.status(404).body(Map.of("message", e.getMessage()));
        } catch (RuntimeException e) {
            return ResponseEntity.internalServerError()
                    .body(Map.of("message", "Failed to delete client database."));
        }
    }

    @PostMapping("/branch")
    public ResponseEntity<String> createBranches(@RequestBody BranchNamesRequest request) {
        return ResponseEntity.ok("Branches created successfully");
    }

    @GetMapping("/branch/all")
    public ResponseEntity<List<String>> getAllBranches() {
        return ResponseEntity.ok(List.of());
    }

    @PutMapping("/branch/{oldBranchName}")
    public ResponseEntity<String> updateBranch(
            @PathVariable String oldBranchName,
            @RequestParam String newBranchName) {
        return ResponseEntity.ok("Branch updated successfully");
    }

    @DeleteMapping("/branch/{branchName}")
    public ResponseEntity<String> deleteBranch(@PathVariable String branchName) {
        return ResponseEntity.ok("Branch deleted successfully");
    }

    private boolean isBCryptHash(String password) {
        return password.startsWith("$2a$") || password.startsWith("$2b$") || password.startsWith("$2y$");
    }
}
