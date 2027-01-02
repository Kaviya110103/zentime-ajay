package com.example.demo.controller;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.ArrayList;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.stream.Collectors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.sql.DataSource;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.Resource;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.CrossOrigin;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import com.example.demo.MODELS.EmailDetails;
import com.example.demo.MODELS.AdditionalWorkingDayType;
import com.example.demo.MODELS.Employee;
import com.example.demo.MODELS.EmployeeAdditionalWorkingDay;
import com.example.demo.MODELS.EmployeeNetPayment;
import com.example.demo.repo.EmployeeNetPaymentRepository;
import com.example.demo.repo.EmployeeRepository;
import com.example.demo.service.AdditionalWorkingDayService;
import com.example.demo.service.EmailService;
import com.example.demo.service.EmployeeService;
import com.example.demo.service.EmployeeProfileImageStorageService;
import com.example.demo.service.PushNotificationService;
import com.example.demo.tenant.TenantContext;
import com.example.demo.logging.RequestLogContext;
import jakarta.servlet.http.HttpServletRequest;

@RestController
@RequestMapping("/api/employees")   // https://test.zentime.co.in
@CrossOrigin(originPatterns = "${app.cors.allowed-origin-patterns:*}") // Allow frontend to access
public class EmployeeController {
    private static final Logger logger = LoggerFactory.getLogger(EmployeeController.class);
    private static final String EMPLOYEE_LIMIT_EXCEEDED_MESSAGE =
            "Employee limit exceeded. Kindly contact Super Admin.";

    private final PasswordEncoder passwordEncoder;
    private final EmployeeService employeeService;
    private final EmployeeNetPaymentRepository employeeNetPaymentRepository;
    private final EmployeeRepository employeeRepository;
    private final AdditionalWorkingDayService additionalWorkingDayService;
    private final JdbcTemplate masterJdbcTemplate;
    private final EmailService emailService;
    private final PushNotificationService pushNotificationService;
    private final com.example.demo.service.SchemaMaintenanceService schemaMaintenanceService;
    private final EmployeeProfileImageStorageService profileImageStorageService;

    public EmployeeController(PasswordEncoder passwordEncoder, EmployeeService employeeService,
            EmployeeNetPaymentRepository employeeNetPaymentRepository, EmployeeRepository employeeRepository,
            AdditionalWorkingDayService additionalWorkingDayService,
            @org.springframework.beans.factory.annotation.Qualifier("masterDataSource") DataSource masterDataSource,
            EmailService emailService,
            PushNotificationService pushNotificationService,
            com.example.demo.service.SchemaMaintenanceService schemaMaintenanceService,
            EmployeeProfileImageStorageService profileImageStorageService) {
        this.passwordEncoder = passwordEncoder;
        this.employeeService = employeeService;
        this.employeeNetPaymentRepository = employeeNetPaymentRepository;
        this.employeeRepository = employeeRepository;
        this.additionalWorkingDayService = additionalWorkingDayService;
        this.masterJdbcTemplate = new JdbcTemplate(masterDataSource);
        this.emailService = emailService;
        this.pushNotificationService = pushNotificationService;
        this.schemaMaintenanceService = schemaMaintenanceService;
        this.profileImageStorageService = profileImageStorageService;
    }

    
          @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<?> createEmployee(@RequestBody Employee employee) {
        schemaMaintenanceService.ensureEmployeeSchema();
        if (employee.getClientId() == null) {
            return ResponseEntity.badRequest().build(); // must supply clientId
        }

        Integer employeeLimit;
        try {
            employeeLimit = resolveEmployeeLimitForClient(employee.getClientId());
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().build();
        }
        long currentEmployeeCount = employeeRepository.countByClientIdAndEmploymentStatusIgnoreCase(employee.getClientId(), "ACTIVE");
        if (employeeLimit != null && employeeLimit > 0 && currentEmployeeCount >= employeeLimit) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(EMPLOYEE_LIMIT_EXCEEDED_MESSAGE);
        }

        String companyCode;
        String companyName;
        try {
            companyCode = resolveCompanyCodeForClient(employee.getClientId());
            companyName = resolveCompanyNameForClient(employee.getClientId());
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().build();
        }
        employee.setCompanyCode(companyCode);

        String requestedEmail = employee.getEmail() == null ? "" : employee.getEmail().trim().toLowerCase();
        if (requestedEmail.isBlank()) {
            return ResponseEntity.badRequest().body("Email is required");
        }
        if (employeeRepository.findFirstByEmailIgnoreCase(requestedEmail).isPresent()) {
            return ResponseEntity.status(HttpStatus.CONFLICT).body("Email already exists");
        }
        employee.setEmail(requestedEmail);

        String requestedUsername = employee.getUsername() == null ? "" : employee.getUsername().trim();
        if (requestedUsername.isBlank()) {
            return ResponseEntity.badRequest().body("Username is required");
        }
        if (employeeRepository.findFirstByUsernameIgnoreCase(requestedUsername).isPresent()) {
            return ResponseEntity.status(HttpStatus.CONFLICT).body("Username already exists");
        }
        employee.setUsername(requestedUsername);

        if (employee.getEmployeeCode() != null && !employee.getEmployeeCode().isBlank()) {
            String normalizedCode = employee.getEmployeeCode().trim().toUpperCase();
            if (isEmployeeCodeForCompany(normalizedCode, companyCode)) {
                Optional<Employee> existingCodeOwner = employeeRepository.findByEmployeeCode(normalizedCode);
                if (existingCodeOwner.isPresent()) {
                    return ResponseEntity.status(HttpStatus.CONFLICT).body("Employee code already exists");
                }
                employee.setEmployeeCode(normalizedCode);
            } else {
                // Keep flow intact and force valid default code generation.
                employee.setEmployeeCode(null);
            }
        }

        // Step 1: Plain password (could be pre-set or generated)
        String plainPassword = employee.getPassword();
        if (plainPassword == null || plainPassword.isBlank()) {
            // Optionally generate a random one if not provided
            plainPassword = java.util.UUID.randomUUID().toString().substring(0, 8);
            employee.setPassword(plainPassword);
        }

        // Step 2: Encrypt password
        String encryptedPassword = passwordEncoder.encode(plainPassword);
        employee.setPassword(encryptedPassword);

        Employee createdEmployee;
        try {
            // Step 3: Save (service assigns default employeeCode if blank)
            createdEmployee = employeeService.saveEmployee(employee);
        } catch (DataIntegrityViolationException ex) {
            String msg = resolveUniqueConflictMessage(ex);
            return ResponseEntity.status(HttpStatus.CONFLICT).body(msg);
        }

        // Step 4: Send email with plain password
        EmailDetails emailDetails = new EmailDetails();
        emailDetails.setSender("b.inba.ips444@gmail.com");
        emailDetails.setReceiver(createdEmployee.getEmail());
        emailDetails.setSubject("Employee Account Credentials - " + companyName);

        String message = String.format(
            """
            Dear %s,

            Welcome to %s! We are happy to have you as part of our team.

            Your employee account has been successfully created in the ZenTime application.

            Login Credentials:
            - Username: %s
            - Password: %s

            Company Code: %s

            To get started, please download the ZenTime mobile application using the link below:
            https://play.google.com/store/apps/details?id=com.wingroo.MyNewApp

            After logging in, kindly update your employee profile in the ZenTime app with your correct details. This is important for maintaining accurate records.

            You can also use the app to mark your daily attendance, apply for leave, and stay updated with company announcements.

            For security reasons, we strongly recommend that you change your password after your first login.

            If you face any issues, please contact your organization's admin.

            Regards,
            Admin
            %s""",
            createdEmployee.getFirstName(),
            companyName,
            createdEmployee.getUsername(),
            plainPassword, // unhashed version
            createdEmployee.getCompanyCode(),
            companyName
        );

        emailDetails.setMessage(message);
        boolean emailSent = false;
        try {
            String emailResponse = emailService.sendEmail(emailDetails);
            logger.info(emailResponse);
            emailSent = true;
        } catch (Exception mailEx) {
            logger.warn("Employee credential email failed for employeeId={}", createdEmployee.getId(), mailEx);
        }

        return ResponseEntity.ok().header("X-Employee-Email-Sent", String.valueOf(emailSent)).body(createdEmployee);
    }

    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<?> createEmployeeWithImage(
            @ModelAttribute Employee employee,
            @RequestParam(value = "file", required = false) MultipartFile file) {
        try {
            employee.setProfileImage(profileImageStorageService.normalizeReference(employee.getProfileImage()));
            ResponseEntity<?> createResponse = createEmployee(employee);
            if (!createResponse.getStatusCode().is2xxSuccessful() || !(createResponse.getBody() instanceof Employee createdEmployee)) {
                return createResponse;
            }
            if (file != null && !file.isEmpty()) {
                String imageReference = profileImageStorageService.save(createdEmployee.getId(), file);
                createdEmployee.setProfileImage(imageReference);
                employeeRepository.save(createdEmployee);
                mirrorEmployeeProfileToMaster(createdEmployee);
            }
            return ResponseEntity.ok().headers(createResponse.getHeaders()).body(createdEmployee);
        } catch (IOException e) {
            logger.error("Failed to save image while creating employee", e);
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).body("Image upload failed");
        }
    }

    @GetMapping("/{id}/profile-image")
    public ResponseEntity<String> getProfileImage(@PathVariable Long id) {
        Optional<Employee> optionalEmployee = employeeRepository.findById(id);

        if (!optionalEmployee.isPresent()) {
            return ResponseEntity.notFound().build();
        }

        String profileImageUrl = optionalEmployee.get().getProfileImage();
        return ResponseEntity.ok(profileImageUrl);
    }

    // Get Employee by ID
    @GetMapping("/{id}")
    public ResponseEntity<Employee> getEmployeeById(
            @PathVariable String id,
            @RequestParam(value = "clientId", required = false) Long clientId,
            @RequestHeader(value = "X-Client-Id", required = false) Long headerClientId) {
        Long effectiveClientId = resolveClientId(clientId, headerClientId);
        schemaMaintenanceService.ensureEmployeeSchema();
        Optional<Employee> employeeOptional = resolveEmployeeByIdOrCode(id, effectiveClientId);

        return employeeOptional
                .map(ResponseEntity::ok)
                .orElse(ResponseEntity.notFound().build());
    }

    @GetMapping("/{id}/additional-working-days")
    public ResponseEntity<?> getAdditionalWorkingDays(
            @PathVariable String id,
            @RequestParam(value = "clientId", required = false) Long clientId,
            @RequestHeader(value = "X-Client-Id", required = false) Long headerClientId) {
        Long effectiveClientId = resolveClientId(clientId, headerClientId);
        String tenantDb = resolveTenantDbByClientId(effectiveClientId);
        if (tenantDb != null && !tenantDb.isBlank()) {
            TenantContext.setTenantDb(tenantDb);
        }

        try {
            Optional<Employee> employeeOptional = resolveEmployeeByIdOrCode(id, effectiveClientId);
            if (employeeOptional.isEmpty()) {
                return ResponseEntity.status(HttpStatus.NOT_FOUND).body("Employee not found");
            }

            Employee employee = employeeOptional.get();
            List<Map<String, Object>> response = safeBuildAdditionalWorkingDaysPayload(employee.getId());

            // Fallback to master records for legacy employees when tenant has no rows.
            if (response.isEmpty() && tenantDb != null && !tenantDb.isBlank()) {
                TenantContext.clear();
                Optional<Employee> masterEmployeeOptional = resolveEmployeeByIdOrCode(id, effectiveClientId);
                if (masterEmployeeOptional.isPresent()) {
                    response = safeBuildAdditionalWorkingDaysPayload(masterEmployeeOptional.get().getId());
                }
            }

            return ResponseEntity.ok(response);
        } finally {
            TenantContext.clear();
        }
    }

    @PutMapping("/{id}/additional-working-days")
    @Transactional
    public ResponseEntity<?> updateAdditionalWorkingDays(
            @PathVariable String id,
            @RequestParam(value = "clientId", required = false) Long clientId,
            @RequestHeader(value = "X-Client-Id", required = false) Long headerClientId,
            @RequestBody(required = false) List<AdditionalWorkingDayRequest> additionalWorkingDays) {
        Long effectiveClientId = resolveClientId(clientId, headerClientId);
        String tenantDb = resolveTenantDbByClientId(effectiveClientId);
        if (tenantDb != null && !tenantDb.isBlank()) {
            TenantContext.setTenantDb(tenantDb);
        }

        try {
            schemaMaintenanceService.ensureEmployeeSchema();
            Optional<Employee> employeeOptional = resolveEmployeeByIdOrCode(id, effectiveClientId);
            if (employeeOptional.isEmpty()) {
                return ResponseEntity.status(HttpStatus.NOT_FOUND).body("Employee not found");
            }

            Employee employee = employeeOptional.get();
            List<AdditionalWorkingDayService.AdditionalWorkingDayInput> normalizedInput =
                    toAdditionalWorkingDayInputs(additionalWorkingDays);
            List<EmployeeAdditionalWorkingDay> savedRows =
                    additionalWorkingDayService.replaceForEmployee(employee, normalizedInput);

            if (additionalWorkingDays != null
                    && !additionalWorkingDays.isEmpty()
                    && savedRows.isEmpty()) {
                return ResponseEntity.badRequest().body("No valid additional working days were provided");
            }

            Employee saved = employeeRepository.findById(employee.getId()).orElse(employee);
            mirrorEmployeeProfileToMaster(saved);

            List<Map<String, Object>> response = safeBuildAdditionalWorkingDaysPayload(employee.getId());

            return ResponseEntity.ok(response);
        } finally {
            TenantContext.clear();
        }
    }

    // Get Employee by Username
    @GetMapping("/username/{username}")
    public ResponseEntity<Employee> getEmployeeByUsername(@PathVariable String username) {
        return employeeService.getEmployeeByUsername(username)
                .map(ResponseEntity::ok)
                .orElse(ResponseEntity.notFound().build());
    }

    @GetMapping("/salary/{username}")
    public ResponseEntity<Double> getSalaryByUsername(@PathVariable String username) {
        Optional<Employee> employeeOptional = employeeRepository.findByUsername(username);

        if (employeeOptional.isPresent()) {
            Employee employee = employeeOptional.get();
            return ResponseEntity.ok(employee.getSalary());
        } else {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body(null);
        }
    }

    @GetMapping("/count")
    public ResponseEntity<Map<String, Long>> getEmployeeCount(
            @RequestParam(value = "clientId", required = false) Long clientId,
            @RequestHeader(value = "X-Client-Id", required = false) Long headerClientId) {
        Long effectiveClientId = resolveClientId(clientId, headerClientId);
        try {
            long count = effectiveClientId != null
                    ? employeeRepository.countByClientIdAndEmploymentStatusIgnoreCase(effectiveClientId, "ACTIVE")
                    : employeeRepository.countByEmploymentStatusIgnoreCase("ACTIVE");
            return ResponseEntity.ok(Map.of("count", count));
        } catch (Exception ex) {
            logger.warn("Failed to count employees for clientId={}", effectiveClientId, ex);
            return ResponseEntity.ok(Map.of("count", 0L));
        }
    }

    // Get All Employees
    @GetMapping
    public ResponseEntity<List<Employee>> getAllEmployees(
            @RequestParam(value = "clientId", required = false) Long clientId,
            @RequestParam(value = "status", required = false) String status,
            @RequestHeader(value = "X-Client-Id", required = false) Long headerClientId) {
        Long effectiveClientId = resolveClientId(clientId, headerClientId);
        String requestedStatus = "ARCHIVED".equalsIgnoreCase(status) ? "ARCHIVED" : "ACTIVE";
        try {
            schemaMaintenanceService.ensureEmployeeSchema();
            if (effectiveClientId != null) {
                return ResponseEntity.ok(employeeService.getEmployeesByClientIdAndStatus(effectiveClientId, requestedStatus));
            }
            return ResponseEntity.ok(employeeService.getEmployeesByStatus(requestedStatus));
        } catch (Exception ex) {
            logger.warn("Failed to load employees for clientId={}", effectiveClientId, ex);
            return ResponseEntity.ok(List.of());
        }
    }

    @GetMapping("/details/{username}/{password}")
    public ResponseEntity<Employee> getEmployeeByUsernameAndPassword(@PathVariable String username, @PathVariable String password) {
        Optional<Employee> employeeOptional = employeeRepository.findByUsername(username);

        if (employeeOptional.isPresent()) {
            Employee employee = employeeOptional.get();
           
            // Check if the password matches
            if (employee.getPassword().equals(password)) {
                return ResponseEntity.ok(employee);  // Return the entire employee details
            } else {
                return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(null);  // Password does not match
            }
        } else {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body(null);  // Employee not found
        }
    }

    @PutMapping("/update/{id}")
    public ResponseEntity<Object> updateEmployee(
            @PathVariable Long id,
            @RequestParam(value = "clientId", required = false) Long clientId,
            @RequestHeader(value = "X-Client-Id", required = false) Long headerClientId,
            @RequestBody Employee updatedEmployeeData) {

        Long effectiveClientId = resolveClientId(clientId, headerClientId);
        schemaMaintenanceService.ensureEmployeeSchema();
        if (effectiveClientId == null) {
            effectiveClientId = updatedEmployeeData.getClientId();
        }

        String resolvedTenantDb = resolveTenantDbByClientId(effectiveClientId);
        if (resolvedTenantDb == null || resolvedTenantDb.isBlank()) {
            String fallbackCompanyCode = updatedEmployeeData.getCompanyCode();
            if ((fallbackCompanyCode == null || fallbackCompanyCode.isBlank()) && effectiveClientId != null) {
                try {
                    fallbackCompanyCode = resolveCompanyCodeForClient(effectiveClientId);
                } catch (IllegalArgumentException ignored) {
                    // keep fallback null
                }
            }
            resolvedTenantDb = resolveTenantDbByCompanyCode(fallbackCompanyCode);
        }

        if (resolvedTenantDb != null && !resolvedTenantDb.isBlank()) {
            TenantContext.setTenantDb(resolvedTenantDb);
            logger.info("Tenant context set for updateEmployee. tenantDb={}, employeeId={}", resolvedTenantDb, id);
        }

        try {
            Optional<Employee> optionalEmployee = effectiveClientId != null
                    ? employeeRepository.findByIdAndClientId(id, effectiveClientId)
                    : employeeRepository.findById(id);
            if (optionalEmployee.isEmpty()) {
                return ResponseEntity.status(HttpStatus.NOT_FOUND).body("Employee not found with ID: " + id);
            }

            Employee existingEmployee = optionalEmployee.get();
            Map<String, String> oldProfileSnapshot = snapshotEmployeeForNotification(existingEmployee);

            String requestedEmail = updatedEmployeeData.getEmail() == null
                    ? null
                    : updatedEmployeeData.getEmail().trim().toLowerCase();
            if (requestedEmail == null || requestedEmail.isBlank()) {
                return ResponseEntity.badRequest().body("Email is required");
            }
            Optional<Employee> existingEmailOwner = employeeRepository.findByEmailIgnoreCaseAndIdNot(requestedEmail, id);
            if (existingEmailOwner.isPresent() && !existingEmailOwner.get().getId().equals(id)) {
                return ResponseEntity.status(HttpStatus.CONFLICT).body("Email already exists");
            }
            String requestedUsername = updatedEmployeeData.getUsername() == null
                    ? null
                    : updatedEmployeeData.getUsername().trim();
            if (requestedUsername == null || requestedUsername.isBlank()) {
                return ResponseEntity.badRequest().body("Username is required");
            }
            Optional<Employee> existingUsernameOwner =
                    employeeRepository.findByUsernameIgnoreCaseAndIdNot(requestedUsername, id);
            if (existingUsernameOwner.isPresent()) {
                return ResponseEntity.status(HttpStatus.CONFLICT).body("Username already exists");
            }

            // Update fields (password handled separately below)
            existingEmployee.setFirstName(updatedEmployeeData.getFirstName());
            existingEmployee.setLastName(updatedEmployeeData.getLastName());
            existingEmployee.setMobile(updatedEmployeeData.getMobile());
            existingEmployee.setGender(updatedEmployeeData.getGender());
            existingEmployee.setPosition(updatedEmployeeData.getPosition());
            existingEmployee.setBranch(updatedEmployeeData.getBranch());
            existingEmployee.setUsername(requestedUsername);
            existingEmployee.setDob(updatedEmployeeData.getDob());
            existingEmployee.setEmail(requestedEmail);
            existingEmployee.setProfileImage(normalizeProfileImageUrl(updatedEmployeeData.getProfileImage()));
            existingEmployee.setAddress(updatedEmployeeData.getAddress());
            existingEmployee.setAlternativeMobile(updatedEmployeeData.getAlternativeMobile());
            existingEmployee.setDateOfJoining(updatedEmployeeData.getDateOfJoining());
            existingEmployee.setResetToken(updatedEmployeeData.getResetToken());
            existingEmployee.setSalary(normalizeSalaryValue(updatedEmployeeData.getSalary()));
            existingEmployee.setWeekOff(updatedEmployeeData.getWeekOff());
            existingEmployee.setShiftStartTime(updatedEmployeeData.getShiftStartTime());
            existingEmployee.setShiftEndTime(updatedEmployeeData.getShiftEndTime());
            existingEmployee.setShiftStart(updatedEmployeeData.getShiftStart());
            existingEmployee.setShiftEnd(updatedEmployeeData.getShiftEnd());
            existingEmployee.setLeavePolicyType(updatedEmployeeData.getLeavePolicyType());
            existingEmployee.setCasualLeaveBalance(updatedEmployeeData.getCasualLeaveBalance());
            existingEmployee.setPermissionAllowancePerMonth(updatedEmployeeData.getPermissionAllowancePerMonth());
            existingEmployee.setPermissionHoursAllowed(updatedEmployeeData.getPermissionHoursAllowed());
            if (updatedEmployeeData.getAdditionalWorkingDaysConfig() != null) {
                existingEmployee.setAdditionalWorkingDaysConfig(updatedEmployeeData.getAdditionalWorkingDaysConfig());
            }

            // Strong password update handling:
            // If password is present and non-blank in payload, treat it as NEW raw password
            // and always persist a fresh encoded hash.
            String requestedPassword = updatedEmployeeData.getPassword();
            if (requestedPassword != null) {
                requestedPassword = requestedPassword.trim();
                if (!requestedPassword.isEmpty()) {
                    String encodedNewPassword = passwordEncoder.encode(requestedPassword);
                    existingEmployee.setPassword(encodedNewPassword);
                    mirrorPasswordToMaster(existingEmployee, encodedNewPassword);
                    logger.info("Password updated for employeeId={}", id);
                }
            }
        

            String companyCode = updatedEmployeeData.getCompanyCode();
            try {
                companyCode = resolveCompanyCodeForClient(existingEmployee.getClientId());
            } catch (IllegalArgumentException e) {
                return ResponseEntity.badRequest().body("Invalid client mapping for employee");
            }
            existingEmployee.setCompanyCode(companyCode);

            String requestedCode = updatedEmployeeData.getEmployeeCode();
            String finalEmployeeCode;
            if (requestedCode == null || requestedCode.isBlank()) {
                finalEmployeeCode = buildDefaultEmployeeCode(companyCode, existingEmployee.getId());
            } else {
                String normalizedRequestedCode = requestedCode.trim().toUpperCase();
                finalEmployeeCode = isEmployeeCodeForCompany(normalizedRequestedCode, companyCode)
                        ? normalizedRequestedCode
                        : buildDefaultEmployeeCode(companyCode, existingEmployee.getId());
            }

            Optional<Employee> existingCodeOwner = employeeRepository.findByEmployeeCode(finalEmployeeCode);
            if (existingCodeOwner.isPresent() && !existingCodeOwner.get().getId().equals(id)) {
                return ResponseEntity.status(HttpStatus.CONFLICT).body("employeeCode already exists");
            }

            existingEmployee.setEmployeeCode(finalEmployeeCode);

            if (updatedEmployeeData.getAdditionalWorkingDays() != null) {
                List<AdditionalWorkingDayService.AdditionalWorkingDayInput> normalizedInput =
                        updatedEmployeeData.getAdditionalWorkingDays().stream()
                                .map(day -> day == null ? null : new AdditionalWorkingDayService.AdditionalWorkingDayInput(
                                        day.getDayType(),
                                        day.getTimeIn(),
                                        day.getTimeOut()))
                                .collect(Collectors.toList());
                additionalWorkingDayService.replaceForEmployee(existingEmployee, normalizedInput);
            }

            try {
                employeeRepository.save(existingEmployee);
                try {
                    mirrorEmployeeProfileToMaster(existingEmployee);
                } catch (Exception mirrorEx) {
                    logger.warn("Employee master mirror failed for employeeId={}: {}", id, mirrorEx.getMessage());
                }
                try {
                    sendProfileUpdateEmail(existingEmployee, oldProfileSnapshot);
                } catch (Exception mailEx) {
                    logger.warn("Employee profile update email failed for employeeId={}: {}", id, mailEx.getMessage());
                }
                return ResponseEntity.ok(existingEmployee);
            } catch (DataIntegrityViolationException ex) {
                String msg = resolveUniqueConflictMessage(ex);
                return ResponseEntity.status(HttpStatus.CONFLICT).body(msg);
            } catch (Exception ex) {
                logger.error("Employee update failed for employeeId={}", id, ex);
                return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).body("Employee update failed");
            }
        } finally {
            TenantContext.clear();
        }
    }

    @PostMapping("/{id}/change-password")
    public ResponseEntity<Object> changePassword(
            @PathVariable Long id,
            @RequestParam(value = "clientId", required = false) Long clientId,
            @RequestHeader(value = "X-Client-Id", required = false) Long headerClientId,
            @RequestBody Map<String, String> payload) {

        Long effectiveClientId = resolveClientId(clientId, headerClientId);
        String tenantDb = resolveTenantDbByClientId(effectiveClientId);
        if (tenantDb != null && !tenantDb.isBlank()) {
            TenantContext.setTenantDb(tenantDb);
        }

        try {
            Optional<Employee> employeeOptional = effectiveClientId != null
                    ? employeeRepository.findByIdAndClientId(id, effectiveClientId)
                    : employeeRepository.findById(id);

            if (employeeOptional.isEmpty()) {
                return ResponseEntity.status(HttpStatus.NOT_FOUND).body("Employee not found with ID: " + id);
            }

            String newPassword = payload.get("newPassword");
            String currentPassword = payload.get("currentPassword");

            if (newPassword == null || newPassword.trim().isEmpty()) {
                return ResponseEntity.badRequest().body("newPassword is required");
            }

            Employee employee = employeeOptional.get();
            String storedPassword = employee.getPassword();

            // If current password is provided, validate it.
            if (currentPassword != null && !currentPassword.isBlank()) {
                boolean hashMatch = storedPassword != null && passwordEncoder.matches(currentPassword, storedPassword);
                boolean plainMatch = storedPassword != null && currentPassword.equals(storedPassword);
                if (!hashMatch && !plainMatch) {
                    return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body("Current password is incorrect");
                }
            }

            employee.setPassword(passwordEncoder.encode(newPassword.trim()));
            mirrorPasswordToMaster(employee, employee.getPassword());
            employeeRepository.save(employee);
            logger.info("Password changed via dedicated endpoint for employeeId={}", id);

            return ResponseEntity.ok(Map.of("message", "Password updated successfully"));
        } finally {
            TenantContext.clear();
        }
    }

    private String resolveUniqueConflictMessage(DataIntegrityViolationException ex) {
        String message = ex == null ? null : ex.getMostSpecificCause() == null
                ? ex.getMessage()
                : ex.getMostSpecificCause().getMessage();
        if (message == null) {
            return "Duplicate value exists";
        }
        String normalized = message.toLowerCase();
        if (normalized.contains("email") || normalized.contains("email_id")) {
            return "Email already exists";
        }
        if (normalized.contains("username")) {
            return "Username already exists";
        }
        if (normalized.contains("employee_code")) {
            return "Employee code already exists";
        }
        return "Duplicate value exists";
    }

    private Double normalizeSalaryValue(Double salary) {
        if (salary == null) {
            return null;
        }
        return BigDecimal.valueOf(salary)
                .setScale(2, RoundingMode.HALF_UP)
                .doubleValue();
    }

    @PutMapping("/{id}/employee-code")
    public ResponseEntity<Object> updateEmployeeCode(
            @PathVariable Long id,
            @RequestParam(value = "clientId", required = false) Long clientId,
            @RequestHeader(value = "X-Client-Id", required = false) Long headerClientId,
            @RequestBody Map<String, String> payload) {

        Long effectiveClientId = resolveClientId(clientId, headerClientId);
        Optional<Employee> optionalEmployee = effectiveClientId != null
                ? employeeRepository.findByIdAndClientId(id, effectiveClientId)
                : employeeRepository.findById(id);
        if (optionalEmployee.isEmpty()) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body("Employee not found with ID: " + id);
        }

        String newEmployeeCode = payload.get("employeeCode");
        if (newEmployeeCode == null || newEmployeeCode.trim().isEmpty()) {
            return ResponseEntity.badRequest().body("employeeCode is required");
        }

        String trimmedCode = newEmployeeCode.trim().toUpperCase();
        Employee employee = optionalEmployee.get();
        String expectedCompanyCode;
        try {
            expectedCompanyCode = resolveCompanyCodeForClient(employee.getClientId());
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body("Invalid client mapping for employee");
        }
        if (!isEmployeeCodeForCompany(trimmedCode, expectedCompanyCode)) {
            return ResponseEntity.badRequest().body("employeeCode must start with " + expectedCompanyCode + ".");
        }

        Optional<Employee> existingCodeOwner = employeeRepository.findByEmployeeCode(trimmedCode);
        if (existingCodeOwner.isPresent() && !existingCodeOwner.get().getId().equals(id)) {
            return ResponseEntity.status(HttpStatus.CONFLICT).body("employeeCode already exists");
        }

        employee.setEmployeeCode(trimmedCode);
        employeeRepository.save(employee);

        return ResponseEntity.ok(employee);
    }

    // Delete Employee by ID
    @PutMapping("/{id}/archive")
    public ResponseEntity<Object> archiveEmployeeById(
            @PathVariable Long id,
            @RequestParam(value = "clientId", required = false) Long clientId,
            @RequestHeader(value = "X-Client-Id", required = false) Long headerClientId) {
        Long effectiveClientId = resolveClientId(clientId, headerClientId);
        String tenantDb = resolveTenantDbByClientId(effectiveClientId);
        if (tenantDb != null && !tenantDb.isBlank()) {
            TenantContext.setTenantDb(tenantDb);
        }

        try {
            schemaMaintenanceService.ensureEmployeeSchema();
            Optional<Employee> employeeOptional = effectiveClientId != null
                    ? employeeRepository.findByIdAndClientId(id, effectiveClientId)
                    : employeeRepository.findById(id);
            if (employeeOptional.isEmpty()) {
                return ResponseEntity.notFound().build();
            }

            Employee employee = employeeOptional.get();
            employee.setEmploymentStatus("ARCHIVED");
            Employee archivedEmployee = employeeRepository.save(employee);
            mirrorEmployeeProfileToMaster(archivedEmployee);
            return ResponseEntity.ok(archivedEmployee);
        } catch (Exception ex) {
            logger.error("Unable to archive employeeId={}", id, ex);
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                    .body("Unable to archive employee");
        } finally {
            TenantContext.clear();
        }
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<Object> deleteEmployeeById(
            @PathVariable Long id,
            @RequestParam(value = "clientId", required = false) Long clientId,
            @RequestHeader(value = "X-Client-Id", required = false) Long headerClientId) {
        try {
            Long effectiveClientId = resolveClientId(clientId, headerClientId);
            if (effectiveClientId != null) {
                Optional<Employee> employeeOptional = employeeRepository.findByIdAndClientId(id, effectiveClientId);
                if (employeeOptional.isEmpty()) {
                    return ResponseEntity.notFound().build();
                }
            } else if (!employeeRepository.existsById(id)) {
                return ResponseEntity.notFound().build();
            }
            employeeService.deleteEmployeeById(id);
            return ResponseEntity.noContent().build();
        } catch (DataIntegrityViolationException ex) {
            logger.warn("Failed to delete employeeId={} due to data integrity constraints", id, ex);
            String message = ex.getMostSpecificCause() != null
                    ? ex.getMostSpecificCause().getMessage()
                    : ex.getMessage();
            return ResponseEntity.status(HttpStatus.CONFLICT)
                    .body(message == null ? "Unable to delete employee due to dependent records" : message);
        } catch (Exception ex) {
            logger.error("Unexpected failure while deleting employeeId={}", id, ex);
            Throwable root = ex;
            while (root.getCause() != null && root.getCause() != root) {
                root = root.getCause();
            }
            String message = root.getMessage() != null ? root.getMessage() : ex.getMessage();
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                    .body(message == null ? "Unable to delete employee due to an internal error" : message);
        }
    }

    @DeleteMapping("/delete/{username}")
    public ResponseEntity<Object> deleteEmployeeByUsername(@PathVariable String username) {
        Optional<Employee> employeeOptional = employeeRepository.findByUsername(username);

        if (employeeOptional.isPresent()) {
            try {
                employeeService.deleteEmployeeById(employeeOptional.get().getId());
                return ResponseEntity.noContent().build();  // Return 204 No Content after successful deletion
            } catch (DataIntegrityViolationException ex) {
                logger.warn("Failed to delete employee username={} due to data integrity constraints", username, ex);
                String message = ex.getMostSpecificCause() != null
                        ? ex.getMostSpecificCause().getMessage()
                        : ex.getMessage();
                return ResponseEntity.status(HttpStatus.CONFLICT)
                        .body(message == null ? "Unable to delete employee due to dependent records" : message);
            } catch (Exception ex) {
                logger.error("Unexpected failure while deleting employee username={}", username, ex);
                Throwable root = ex;
                while (root.getCause() != null && root.getCause() != root) {
                    root = root.getCause();
                }
                String message = root.getMessage() != null ? root.getMessage() : ex.getMessage();
                return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                        .body(message == null ? "Unable to delete employee due to an internal error" : message);
            }
        }
        return ResponseEntity.status(HttpStatus.NOT_FOUND).body("Employee not found");  // Return 404 if employee not found
    }

    // Upload or update profile image URL
    @PutMapping("/{id}/profile-image")
    public ResponseEntity<Employee> updateProfileImage(
            @PathVariable Long id,
            @RequestParam("imageUrl") String imageUrl,
            @RequestParam(value = "clientId", required = false) Long clientId,
            @RequestHeader(value = "X-Client-Id", required = false) Long headerClientId) {

        Long effectiveClientId = resolveClientId(clientId, headerClientId);
        String tenantDb = resolveTenantDbByClientId(effectiveClientId);
        if (tenantDb != null && !tenantDb.isBlank()) {
            TenantContext.setTenantDb(tenantDb);
        }

        Optional<Employee> optionalEmployee = effectiveClientId != null
                ? employeeRepository.findByIdAndClientId(id, effectiveClientId)
                : employeeRepository.findById(id);

        if (!optionalEmployee.isPresent()) {
            TenantContext.clear();
            return ResponseEntity.status(HttpStatus.NOT_FOUND).build();
        }

        try {
            Employee employee = optionalEmployee.get();
            employee.setProfileImage(profileImageStorageService.normalizeReference(imageUrl));
            employeeRepository.save(employee);
            mirrorEmployeeProfileToMaster(employee);
            return ResponseEntity.ok(employee);
        } finally {
            TenantContext.clear();
        }
    }

    // Delete profile image (set to null or default)
    @DeleteMapping("/{id}/profile-image")
    public ResponseEntity<Employee> deleteProfileImage(@PathVariable Long id) {
        Optional<Employee> optionalEmployee = employeeRepository.findById(id);

        if (!optionalEmployee.isPresent()) {
            return ResponseEntity.notFound().build();
        }

        Employee employee = optionalEmployee.get();
        employee.setProfileImage(null);  // Or set a default image path
        employeeRepository.save(employee);

        return ResponseEntity.ok(employee);
    }

    @PostMapping("/login")
    public ResponseEntity<Object> loginEmployee(@RequestBody Map<String, String> loginData) {
        long started = System.nanoTime();
        String username = loginData.get("username");
        String rawPassword = loginData.get("password");
        String companyCode = loginData.get("companyCode");
        String pushToken = loginData.get("pushToken");

        if (username != null) {
            username = username.trim();
        }
        if (companyCode != null) {
            companyCode = companyCode.trim();
        }
        if (rawPassword == null || rawPassword.isBlank() || username == null || username.isBlank()) {
            logger.warn("event=LOGIN_FAILED correlationId={} reason=MISSING_CREDENTIALS username={} companyCode={} status=401 durationMs={}",
                    RequestLogContext.correlationId(), username, companyCode, 0);
            return ResponseEntity.status(401).body(Map.of("error", "Invalid username or password"));
        }

        logger.info("event=LOGIN_ATTEMPT correlationId={} username={} companyCode={}",
                RequestLogContext.correlationId(), username, companyCode);

        String tenantDb = resolveTenantDbByCompanyCode(companyCode);
        if (tenantDb != null && !tenantDb.isBlank()) {
            TenantContext.setTenantDb(tenantDb);
            schemaMaintenanceService.ensureEmployeeSchema();
        } else if (companyCode != null && !companyCode.isBlank()) {
            logger.warn("event=TENANT_NOT_FOUND correlationId={} username={} companyCode={} status=401 durationMs={}",
                    RequestLogContext.correlationId(), username, companyCode, elapsedMs(started));
        }

        try {
            Optional<Employee> employeeOptional = employeeRepository.findFirstByUsernameIgnoreCase(username);
            boolean tenantUserFound = employeeOptional.isPresent();

            if (employeeOptional.isPresent()) {
                Employee employee = employeeOptional.get();
                if ("ARCHIVED".equalsIgnoreCase(employee.getEmploymentStatus())) {
                    return ResponseEntity.status(HttpStatus.FORBIDDEN)
                            .body(Map.of("error", "This employee has been archived"));
                }
                String storedPassword = employee.getPassword();
                boolean hashMatch = storedPassword != null && passwordEncoder.matches(rawPassword, storedPassword);
                boolean plainMatch = storedPassword != null && rawPassword.equals(storedPassword);

                if (hashMatch || plainMatch) {
                    // Auto-upgrade legacy/plain passwords to encoded on successful login.
                    if (plainMatch) {
                        employee.setPassword(passwordEncoder.encode(rawPassword));
                        employeeRepository.save(employee);
                        logger.info("event=LEGACY_PASSWORD_UPGRADED correlationId={} employeeId={} clientId={} username={} tenantDb={}",
                                RequestLogContext.correlationId(), employee.getId(), employee.getClientId(), username, tenantDb);
                    }
                    if (pushToken != null && !pushToken.isBlank()) {
                        pushNotificationService.registerToken(employee, pushToken);
                    }
                    pushNotificationService.notifyLogin(employee);
                    logger.info("event=LOGIN_SUCCESS correlationId={} employeeId={} clientId={} username={} companyCode={} tenantDb={} status=200 durationMs={}",
                            RequestLogContext.correlationId(),
                            employee.getId(),
                            employee.getClientId(),
                            username,
                            companyCode,
                            tenantDb,
                            elapsedMs(started));
                    return employeeLoginResponse(employee);
                }
                logger.warn("event=INVALID_PASSWORD correlationId={} employeeId={} clientId={} username={} companyCode={} tenantDb={} status=401 durationMs={}",
                        RequestLogContext.correlationId(),
                        employee.getId(),
                        employee.getClientId(),
                        username,
                        companyCode,
                        tenantDb,
                        elapsedMs(started));
            } else {
                logger.warn("event=EMPLOYEE_NOT_FOUND correlationId={} username={} companyCode={} tenantDb={} tenantUserFound={} status=401 durationMs={}",
                        RequestLogContext.correlationId(), username, companyCode, tenantDb, tenantUserFound, elapsedMs(started));
            }

            return ResponseEntity.status(401).body(Map.of("error", "Invalid username or password"));
        } finally {
            TenantContext.clear();
        }
    }

    private ResponseEntity<Object> employeeLoginResponse(Employee employee) {
        Employee response = new Employee();
        response.setId(employee.getId());
        response.setFirstName(employee.getFirstName());
        response.setLastName(employee.getLastName());
        response.setMobile(employee.getMobile());
        response.setGender(employee.getGender());
        response.setPosition(employee.getPosition());
        response.setBranch(employee.getBranch());
        response.setUsername(employee.getUsername());
        response.setDob(employee.getDob());
        response.setEmail(employee.getEmail());
        response.setProfileImage(employee.getProfileImage());
        response.setAddress(employee.getAddress());
        response.setAlternativeMobile(employee.getAlternativeMobile());
        response.setDateOfJoining(employee.getDateOfJoining());
        response.setResetToken(employee.getResetToken());
        response.setSalary(employee.getSalary());
        response.setWeekOff(employee.getWeekOff());
        response.setShiftStartTime(employee.getShiftStartTime());
        response.setShiftEndTime(employee.getShiftEndTime());
        response.setShiftStart(employee.getShiftStart());
        response.setShiftEnd(employee.getShiftEnd());
        response.setLeavePolicyType(employee.getLeavePolicyType());
        response.setCasualLeaveBalance(employee.getCasualLeaveBalance());
        response.setPermissionAllowancePerMonth(employee.getPermissionAllowancePerMonth());
        response.setPermissionHoursAllowed(employee.getPermissionHoursAllowed());
        response.setAdditionalWorkingDaysConfig(employee.getAdditionalWorkingDaysConfig());
        response.setCompanyCode(employee.getCompanyCode());
        response.setEmployeeCode(employee.getEmployeeCode());
        response.setGuestName(employee.getGuestName());
        response.setGuestStartDate(employee.getGuestStartDate());
        response.setClientId(employee.getClientId());
        response.setEmploymentStatus(employee.getEmploymentStatus());
        return ResponseEntity.ok(response);
    }

    private long elapsedMs(long startedNanos) {
        return (System.nanoTime() - startedNanos) / 1_000_000L;
    }

    @PostMapping("/{id}/push-token")
    public ResponseEntity<Object> registerPushToken(
            @PathVariable Long id,
            @RequestBody Map<String, String> payload) {
        String token = payload.get("token");
        if (token == null || token.isBlank()) {
            return ResponseEntity.badRequest().body("token is required");
        }

        Optional<Employee> employeeOptional = employeeRepository.findById(id);
        if (employeeOptional.isEmpty()) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body("Employee not found");
        }

        pushNotificationService.registerToken(employeeOptional.get(), token);
        return ResponseEntity.ok("Token registered");
    }

    @PostMapping("/{id}/push-test")
    public ResponseEntity<Object> sendTestPush(
            @PathVariable Long id,
            @RequestBody(required = false) Map<String, String> payload) {
        Optional<Employee> employeeOptional = employeeRepository.findById(id);
        if (employeeOptional.isEmpty()) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body("Employee not found");
        }

        String title = payload == null ? null : payload.get("title");
        String body = payload == null ? null : payload.get("body");
        pushNotificationService.sendTest(employeeOptional.get(), title, body);
        return ResponseEntity.ok("Test push sent");
    }

    // Upload image
    @PutMapping("/{id}/upload-image")
    public ResponseEntity<Object> uploadImage(
            @PathVariable Long id,
            @RequestParam("file") MultipartFile file,
            @RequestParam(value = "clientId", required = false) Long clientId,
            @RequestHeader(value = "X-Client-Id", required = false) Long headerClientId) {
        Long effectiveClientId = resolveClientId(clientId, headerClientId);
        String tenantDb = resolveTenantDbByClientId(effectiveClientId);
        if (tenantDb != null && !tenantDb.isBlank()) {
            TenantContext.setTenantDb(tenantDb);
        }

        Optional<Employee> optionalEmployee = effectiveClientId != null
                ? employeeRepository.findByIdAndClientId(id, effectiveClientId)
                : employeeRepository.findById(id);
        if (!optionalEmployee.isPresent()) {
            TenantContext.clear();
            return ResponseEntity.notFound().build();
        }

        try {
            String imageReference = profileImageStorageService.save(id, file);

            Employee employee = optionalEmployee.get();
            employee.setProfileImage(imageReference);
            employeeRepository.save(employee);
            mirrorEmployeeProfileToMaster(employee);

            return ResponseEntity.ok(imageReference);
        } catch (IOException e) {
            return ResponseEntity.status(500).body("Upload failed");
        } finally {
            TenantContext.clear();
        }
    }

    private String normalizeProfileImageUrl(String rawUrl) {
        return profileImageStorageService.normalizeReference(rawUrl);
    }

    // Serve image
    @GetMapping("/image/**")
    public ResponseEntity<Object> getImage(HttpServletRequest request) {
        try {
            String requestUri = request.getRequestURI();
            int imagePathIndex = requestUri.indexOf("/api/employees/image/");
            String imageReference = imagePathIndex >= 0
                    ? requestUri.substring(imagePathIndex + "/api/employees/image/".length())
                    : "";
            EmployeeProfileImageStorageService.StoredImage storedImage =
                    profileImageStorageService.load(imageReference);
            if (storedImage == null) {
                return ResponseEntity.noContent().build();
            }
            return ResponseEntity.ok()
                    .contentType(storedImage.contentType())
                    .body(storedImage.body());
        } catch (IOException e) {
            return ResponseEntity.status(500).build();
        }
    }

    @PostMapping("/calculate-net-payment")
    public ResponseEntity<EmployeeNetPayment> calculateNetPayment(
            @RequestParam Long employeeId,
            @RequestParam int month,
            @RequestParam int year,
            @RequestParam int paidLeaveDayCount,
            @RequestParam int casualLeaveDayCount,
            @RequestParam int holidayCount,
            @RequestParam String paidLeaveType,
            @RequestParam int presentDays
    ) {
        Optional<Employee> employeeOpt = employeeRepository.findById(employeeId);
        if (employeeOpt.isEmpty()) {
            return ResponseEntity.badRequest().build();
        }
        Employee employee = employeeOpt.get();
        EmployeeNetPayment payment = employeeService.calculateNetPayment(
            employee, month, year, paidLeaveDayCount, casualLeaveDayCount, holidayCount, paidLeaveType, presentDays
        );
        employeeNetPaymentRepository.save(payment);
        return ResponseEntity.ok(payment);
    }

    // Additional endpoint to get employees by client ID - FIXED SYNTAX
    @GetMapping("/client/{clientId}")
    public ResponseEntity<List<Employee>> getEmployeesByClientId(@PathVariable Long clientId) {
        List<Employee> employees = employeeRepository.findByClientIdAndEmploymentStatusIgnoreCase(clientId, "ACTIVE");
        return ResponseEntity.ok(employees);
    }

    // Test endpoint to check if controller is working
    @GetMapping("/test")
    public ResponseEntity<String> testEndpoint() {
        return ResponseEntity.ok("Employee Controller is working!");
    }

    private Long resolveClientId(Long requestClientId, Long headerClientId) {
        return requestClientId != null ? requestClientId : headerClientId;
    }

    private String resolveCompanyCodeForClient(Long clientId) {
        if (clientId == null) {
            throw new IllegalArgumentException("clientId is required");
        }
        List<String> rows = masterJdbcTemplate.query(
                "SELECT company_code FROM clients WHERE id = ?",
                (rs, rowNum) -> rs.getString(1),
                clientId
        );
        if (rows.isEmpty()) {
            throw new IllegalArgumentException("Client company code not found");
        }
        String code = rows.get(0);
        if (code == null || code.isBlank()) {
            throw new IllegalArgumentException("Client company code not found");
        }
        return code.trim().toLowerCase();
    }

    private String resolveCompanyNameForClient(Long clientId) {
        if (clientId == null) {
            throw new IllegalArgumentException("clientId is required");
        }
        List<String> rows = masterJdbcTemplate.query(
                "SELECT company_name FROM clients WHERE id = ?",
                (rs, rowNum) -> rs.getString(1),
                clientId
        );
        if (rows.isEmpty()) {
            throw new IllegalArgumentException("Client company name not found");
        }
        String name = rows.get(0);
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("Client company name not found");
        }
        return name.trim();
    }

    private Integer resolveEmployeeLimitForClient(Long clientId) {
        if (clientId == null) {
            throw new IllegalArgumentException("clientId is required");
        }
        List<Integer> rows = masterJdbcTemplate.query(
                "SELECT employee_count FROM clients WHERE id = ?",
                (rs, rowNum) -> rs.getObject(1, Integer.class),
                clientId
        );
        if (rows.isEmpty()) {
            throw new IllegalArgumentException("Client employee count not found");
        }
        return rows.get(0);
    }

    private boolean isEmployeeCodeForCompany(String employeeCode, String companyCode) {
        if (employeeCode == null || companyCode == null) {
            return false;
        }
        return employeeCode.toLowerCase().startsWith(companyCode.toLowerCase() + ".");
    }

    private String buildDefaultEmployeeCode(String companyCode, Long employeeId) {
        return companyCode + ".EMP" + employeeId;
    }

    private String resolveTenantDbByCompanyCode(String companyCode) {
        if (companyCode == null || companyCode.isBlank()) {
            return null;
        }
        List<String> tenantRows = masterJdbcTemplate.query(
                "SELECT tenant_db_name FROM clients WHERE LOWER(company_code) = ? AND provisioning_status = 'ACTIVE'",
                (rs, rowNum) -> rs.getString(1),
                companyCode.trim().toLowerCase()
        );
        if (tenantRows.isEmpty()) {
            return null;
        }
        return tenantRows.get(0);
    }

    private String resolveTenantDbByClientId(Long clientId) {
        if (clientId == null) {
            return null;
        }
        List<String> tenantRows = masterJdbcTemplate.query(
                "SELECT tenant_db_name FROM clients WHERE id = ? AND provisioning_status = 'ACTIVE'",
                (rs, rowNum) -> rs.getString(1),
                clientId
        );
        if (tenantRows.isEmpty()) {
            return null;
        }
        return tenantRows.get(0);
    }

    private void mirrorPasswordToMaster(Employee sourceEmployee, String encodedPassword) {
        if (sourceEmployee == null || encodedPassword == null || encodedPassword.isBlank()) {
            return;
        }

        String currentTenantDb = TenantContext.getTenantDb();
        try {
            TenantContext.clear();
            Optional<Employee> masterOpt = Optional.empty();

            if (sourceEmployee.getId() != null && sourceEmployee.getClientId() != null) {
                masterOpt = employeeRepository.findByIdAndClientId(sourceEmployee.getId(), sourceEmployee.getClientId());
            }
            if (masterOpt.isEmpty() && sourceEmployee.getUsername() != null && sourceEmployee.getClientId() != null) {
                masterOpt = employeeRepository.findByUsernameAndClientId(sourceEmployee.getUsername(), sourceEmployee.getClientId());
            }

            if (masterOpt.isPresent()) {
                Employee masterEmployee = masterOpt.get();
                masterEmployee.setPassword(encodedPassword);
                employeeRepository.save(masterEmployee);
                logger.info("Mirrored password hash to master for employeeId={}", masterEmployee.getId());
            }
        } catch (Exception ex) {
            logger.warn("Failed to mirror password to master for employeeId={}", sourceEmployee.getId(), ex);
        } finally {
            if (currentTenantDb != null && !currentTenantDb.isBlank()) {
                TenantContext.setTenantDb(currentTenantDb);
            }
        }
    }

    private void mirrorEmployeeProfileToMaster(Employee sourceEmployee) {
        if (sourceEmployee == null) {
            return;
        }

        String currentTenantDb = TenantContext.getTenantDb();
        try {
            TenantContext.clear();
            Optional<Employee> masterOpt = Optional.empty();

            if (sourceEmployee.getId() != null && sourceEmployee.getClientId() != null) {
                masterOpt = employeeRepository.findByIdAndClientId(sourceEmployee.getId(), sourceEmployee.getClientId());
            }
            if (masterOpt.isEmpty() && sourceEmployee.getUsername() != null && sourceEmployee.getClientId() != null) {
                masterOpt = employeeRepository.findByUsernameAndClientId(sourceEmployee.getUsername(), sourceEmployee.getClientId());
            }

            if (masterOpt.isEmpty()) {
                logger.warn("Master employee not found while mirroring profile for employeeId={}", sourceEmployee.getId());
                return;
            }

            Employee masterEmployee = masterOpt.get();
            masterEmployee.setFirstName(sourceEmployee.getFirstName());
            masterEmployee.setLastName(sourceEmployee.getLastName());
            masterEmployee.setMobile(sourceEmployee.getMobile());
            masterEmployee.setGender(sourceEmployee.getGender());
            masterEmployee.setPosition(sourceEmployee.getPosition());
            masterEmployee.setBranch(sourceEmployee.getBranch());
            masterEmployee.setUsername(sourceEmployee.getUsername());
            masterEmployee.setDob(sourceEmployee.getDob());
            masterEmployee.setEmail(sourceEmployee.getEmail());
            masterEmployee.setProfileImage(sourceEmployee.getProfileImage());
            masterEmployee.setAddress(sourceEmployee.getAddress());
            masterEmployee.setAlternativeMobile(sourceEmployee.getAlternativeMobile());
            masterEmployee.setDateOfJoining(sourceEmployee.getDateOfJoining());
            masterEmployee.setResetToken(sourceEmployee.getResetToken());
            masterEmployee.setSalary(sourceEmployee.getSalary());
            masterEmployee.setWeekOff(sourceEmployee.getWeekOff());
            masterEmployee.setShiftStartTime(sourceEmployee.getShiftStartTime());
            masterEmployee.setShiftEndTime(sourceEmployee.getShiftEndTime());
            masterEmployee.setShiftStart(sourceEmployee.getShiftStart());
            masterEmployee.setShiftEnd(sourceEmployee.getShiftEnd());
            masterEmployee.setLeavePolicyType(sourceEmployee.getLeavePolicyType());
            masterEmployee.setCasualLeaveBalance(sourceEmployee.getCasualLeaveBalance());
            masterEmployee.setPermissionAllowancePerMonth(sourceEmployee.getPermissionAllowancePerMonth());
            masterEmployee.setPermissionHoursAllowed(sourceEmployee.getPermissionHoursAllowed());
            masterEmployee.setAdditionalWorkingDaysConfig(sourceEmployee.getAdditionalWorkingDaysConfig());
            masterEmployee.setCompanyCode(sourceEmployee.getCompanyCode());
            masterEmployee.setEmployeeCode(sourceEmployee.getEmployeeCode());
            masterEmployee.setClientId(sourceEmployee.getClientId());
            masterEmployee.setEmploymentStatus(sourceEmployee.getEmploymentStatus());

            employeeRepository.save(masterEmployee);
            logger.info("Mirrored profile to master for employeeId={}", masterEmployee.getId());
        } catch (Exception ex) {
            logger.warn("Failed to mirror profile to master for employeeId={}", sourceEmployee.getId(), ex);
        } finally {
            if (currentTenantDb != null && !currentTenantDb.isBlank()) {
                TenantContext.setTenantDb(currentTenantDb);
            }
        }
    }

    private Map<String, String> snapshotEmployeeForNotification(Employee employee) {
        Map<String, String> snapshot = new java.util.LinkedHashMap<>();
        snapshot.put("First Name", safeText(employee.getFirstName()));
        snapshot.put("Last Name", safeText(employee.getLastName()));
        snapshot.put("Email", safeText(employee.getEmail()));
        snapshot.put("Mobile", safeText(employee.getMobile()));
        snapshot.put("Alternative Mobile", safeText(employee.getAlternativeMobile()));
        snapshot.put("Branch", safeText(employee.getBranch()));
        snapshot.put("Position", safeText(employee.getPosition()));
        snapshot.put("Address", safeText(employee.getAddress()));
        snapshot.put("Date of Birth", safeText(employee.getDob()));
        snapshot.put("Date of Joining", safeText(employee.getDateOfJoining()));
        snapshot.put("Salary", safeText(employee.getSalary()));
        snapshot.put("Week Off", safeText(employee.getWeekOff()));
        snapshot.put("Shift Start Time", safeText(employee.getShiftStartTime()));
        snapshot.put("Shift End Time", safeText(employee.getShiftEndTime()));
        snapshot.put("Shift Start", safeText(employee.getShiftStart()));
        snapshot.put("Shift End", safeText(employee.getShiftEnd()));
        snapshot.put("Leave Policy", safeText(employee.getLeavePolicyType()));
        snapshot.put("Casual Leave Balance", safeText(employee.getCasualLeaveBalance()));
        snapshot.put("Permission Allowance/Month", safeText(employee.getPermissionAllowancePerMonth()));
        snapshot.put("Permission Hours Allowed", safeText(employee.getPermissionHoursAllowed()));
        snapshot.put("Employee Code", safeText(employee.getEmployeeCode()));
        snapshot.put("Username", safeText(employee.getUsername()));
        return snapshot;
    }

    private void sendProfileUpdateEmail(Employee employee, Map<String, String> oldProfileSnapshot) {
        if (employee == null || oldProfileSnapshot == null || employee.getEmail() == null || employee.getEmail().isBlank()) {
            return;
        }

        Map<String, String> newSnapshot = snapshotEmployeeForNotification(employee);
        List<String> changedLines = new ArrayList<>();

        for (Map.Entry<String, String> entry : oldProfileSnapshot.entrySet()) {
            String field = entry.getKey();
            String oldValue = entry.getValue();
            String newValue = newSnapshot.getOrDefault(field, "--");
            if (!oldValue.equals(newValue)) {
                changedLines.add(String.format("%s: %s -> %s", field, oldValue, newValue));
            }
        }

        if (changedLines.isEmpty()) {
            return;
        }

        String employeeName = (safeText(employee.getFirstName()) + " " + safeText(employee.getLastName())).trim();
        if (employeeName.isBlank() || employeeName.equals("-- --")) {
            employeeName = safeText(employee.getUsername());
        }

        StringBuilder message = new StringBuilder();
        message.append("Dear ").append(employeeName).append(",\n\n");
        message.append("Your profile details were updated by the admin.\n");
        message.append("Updated fields:\n");
        for (String line : changedLines) {
            message.append("- ").append(line).append("\n");
        }
        message.append("\nIf you did not expect these changes, please contact your administrator.\n\n");
        message.append("Regards,\nZenTime Admin");

        try {
            EmailDetails details = new EmailDetails();
            details.setSender("b.inba.ips444@gmail.com");
            details.setReceiver(employee.getEmail());
            details.setSubject("Profile Updated - ZenTime");
            details.setMessage(message.toString());
            emailService.sendEmail(details);
        } catch (Exception ex) {
            logger.warn("Failed to send profile update email for employeeId={}", employee.getId(), ex);
        }
    }

    private String safeText(Object value) {
        if (value == null) {
            return "--";
        }
        String text = String.valueOf(value).trim();
        return text.isEmpty() ? "--" : text;
    }

    private Optional<Employee> resolveEmployeeByIdOrCode(String idOrCode, Long clientId) {
        if (idOrCode == null || idOrCode.isBlank()) {
            return Optional.empty();
        }

        String normalized = idOrCode.trim();

        Optional<Employee> byNumericId = tryFindByNumericId(normalized, clientId);
        if (byNumericId.isPresent()) {
            return byNumericId;
        }

        Optional<Employee> byCode = employeeRepository.findByEmployeeCode(normalized.toUpperCase());
        if (byCode.isPresent() && (clientId == null || clientId.equals(byCode.get().getClientId()))) {
            return byCode;
        }

        Matcher matcher = Pattern.compile("(?i)(?:^|\\.)EMP(\\d+)$").matcher(normalized);
        if (matcher.find()) {
            return tryFindByNumericId(matcher.group(1), clientId);
        }

        return Optional.empty();
    }

    private Optional<Employee> tryFindByNumericId(String rawId, Long clientId) {
        try {
            Long parsedId = Long.parseLong(rawId);
            if (clientId != null) {
                Optional<Employee> tenantScoped = employeeRepository.findByIdAndClientId(parsedId, clientId);
                if (tenantScoped.isPresent()) {
                    return tenantScoped;
                }
            }
            return employeeRepository.findById(parsedId);
        } catch (NumberFormatException ignored) {
            return Optional.empty();
        }
    }

    private String formatAdditionalWorkingDayLabel(String rawType) {
        if (rawType == null || rawType.isBlank()) {
            return "Additional Working Day";
        }
        String cleaned = rawType.trim().toLowerCase().replace("_", " ");
        String[] words = cleaned.split("\\s+");
        StringBuilder label = new StringBuilder();
        for (String word : words) {
            if (word.isEmpty()) {
                continue;
            }
            if (label.length() > 0) {
                label.append(" ");
            }
            label.append(Character.toUpperCase(word.charAt(0)));
            if (word.length() > 1) {
                label.append(word.substring(1));
            }
        }
        return label.toString();
    }

    private List<Map<String, Object>> buildAdditionalWorkingDaysPayload(Long employeeId) {
        if (employeeId == null) {
            return List.of();
        }
        return additionalWorkingDayService.buildPayload(employeeId);
    }

    private List<Map<String, Object>> safeBuildAdditionalWorkingDaysPayload(Long employeeId) {
        try {
            return buildAdditionalWorkingDaysPayload(employeeId);
        } catch (Exception ex) {
            logger.warn("Failed to build additional working days payload for employeeId={}", employeeId, ex);
            return List.of();
        }
    }

    private AdditionalWorkingDayType parseAdditionalWorkingDayType(String rawType) {
        AdditionalWorkingDayType parsedType = additionalWorkingDayService.parseType(rawType);
        if (parsedType == null && rawType != null && !rawType.isBlank()) {
            logger.warn("Ignoring unsupported additional working day type: {}", rawType);
        }
        return parsedType;
    }

    private List<AdditionalWorkingDayService.AdditionalWorkingDayInput> toAdditionalWorkingDayInputs(
            List<AdditionalWorkingDayRequest> additionalWorkingDays) {
        if (additionalWorkingDays == null || additionalWorkingDays.isEmpty()) {
            return List.of();
        }
        return additionalWorkingDays.stream()
                .map(day -> {
                    if (day == null) {
                        return null;
                    }
                    AdditionalWorkingDayType parsedType = parseAdditionalWorkingDayType(day.dayType);
                    if (parsedType == null) {
                        return null;
                    }
                    return new AdditionalWorkingDayService.AdditionalWorkingDayInput(
                            parsedType,
                            day.timeIn,
                            day.timeOut);
                })
                .collect(Collectors.toList());
    }

    public static class AdditionalWorkingDayRequest {
        public String dayType;
        public String timeIn;
        public String timeOut;
    }
}
