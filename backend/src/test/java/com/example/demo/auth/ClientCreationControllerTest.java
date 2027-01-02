package com.example.demo.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.example.demo.MODELS.Client;
import com.example.demo.MODELS.EmailDetails;
import com.example.demo.controller.ClientController;
import com.example.demo.service.ClientService;
import com.example.demo.service.EmailService;
import com.example.demo.service.PushNotificationService;

class ClientCreationControllerTest {
    private ClientService clients;
    private EmailService email;
    private MockMvc mvc;
    private BCryptPasswordEncoder encoder;

    private static final String REQUEST = """
            {"clientName":"QA Client","companyName":"QA Company","companyCode":"QA001",
             "mobileNumber":"9999999999","emailAddress":"qa@example.test","address":"QA",
             "employeeCount":5,"registeredDate":"2026-09-01","workingHours":"8",
             "username":"qaadmin","password":"qa-test-password"}
            """;

    @BeforeEach
    void setup() {
        clients = mock(ClientService.class);
        email = mock(EmailService.class);
        encoder = new BCryptPasswordEncoder();
        mvc = MockMvcBuilders.standaloneSetup(new ClientController(clients, encoder, email,
                mock(PushNotificationService.class))).build();
        when(clients.createClient(any(Client.class))).thenAnswer(call -> {
            Client client = call.getArgument(0);
            assertThat(encoder.matches("qa-test-password", client.getPassword())).isTrue();
            client.setId(42L);
            client.setProvisioningStatus("ACTIVE");
            return client;
        });
    }

    @Test
    void creationReturnsSuccessWhenEmailIsSent() throws Exception {
        when(email.sendEmail(any(EmailDetails.class))).thenReturn("Email sent successfully!");
        mvc.perform(post("/api/clients").contentType("application/json").content(REQUEST))
                .andExpect(status().isCreated())
                .andExpect(header().string("Location", "/api/clients/42"))
                .andExpect(jsonPath("$.id").value(42))
                .andExpect(jsonPath("$.emailSent").value(true))
                .andExpect(jsonPath("$.password").doesNotExist());
    }

    @Test
    void emailFailureDoesNotTurnPersistedClientIntoFailedCreation() throws Exception {
        when(email.sendEmail(any(EmailDetails.class))).thenThrow(new IllegalStateException("Mail unavailable"));
        mvc.perform(post("/api/clients").contentType("application/json").content(REQUEST))
                .andExpect(status().isCreated())
                .andExpect(header().string("Location", "/api/clients/42"))
                .andExpect(jsonPath("$.provisioningStatus").value("ACTIVE"))
                .andExpect(jsonPath("$.emailSent").value(false))
                .andExpect(jsonPath("$.password").doesNotExist());
    }

    @Test
    void duplicateClientStillReturnsConflictWithoutSendingEmail() throws Exception {
        when(clients.createClient(any(Client.class))).thenThrow(new IllegalStateException("Client already exists"));
        mvc.perform(post("/api/clients").contentType("application/json").content(REQUEST))
                .andExpect(status().is(HttpStatus.CONFLICT.value()));
        verifyNoInteractions(email);
    }
}
