package com.prestigeplanner.user.unit;

import com.prestigeplanner.user.config.SecurityConfig;
import com.prestigeplanner.user.controller.UserController;
import com.prestigeplanner.user.dto.response.NotificationRecipientResponse;
import com.prestigeplanner.user.dto.response.UserResponse;
import com.prestigeplanner.user.service.UserService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;
import java.util.UUID;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import org.springframework.http.MediaType;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
@WebMvcTest(value = UserController.class, properties = "prestigeplanner.user.obligations.payment-token=payment-test-token")
@Import(SecurityConfig.class)
class UserControllerContractTest {
    @Autowired MockMvc mvc;
    @MockBean UserService users;
    @MockBean JwtDecoder decoder;

    @Test
    void internalBankAccountReturnsOrganizerBankFields() throws Exception {
        UUID id = UUID.randomUUID();
        when(users.findBankAccount(id, "ORGANIZER"))
                .thenReturn(new UserService.BankAccount("Vietcombank", "0071008899889", "PRESTIGE EVENTS JSC"));
        mvc.perform(get("/internal/users/{id}/bank-account", id).header("X-Service-Token", "payment-test-token"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.bankName").value("Vietcombank"))
                .andExpect(jsonPath("$.accountNumber").value("0071008899889"))
                .andExpect(jsonPath("$.accountOwner").value("PRESTIGE EVENTS JSC"))
                .andExpect(jsonPath("$.bankAccount").doesNotExist())
                .andExpect(jsonPath("$.bankOwner").doesNotExist());
    }

    @Test
    void internalBankAccountRequiresPaymentToken() throws Exception {
        UUID id = UUID.randomUUID();
        mvc.perform(get("/internal/users/{id}/bank-account", id)).andExpect(status().isUnauthorized());
        for (String token : List.of("", "wrong", "payment-test-tokeN", "payment-test-token-extra")) {
            mvc.perform(get("/internal/users/{id}/bank-account", id).header("X-Service-Token", token))
                    .andExpect(status().isUnauthorized());
        }
        org.mockito.Mockito.verifyNoInteractions(users);
    }

    @Test
    void internalBankAccountWithoutOrganizerProfileReturns404() throws Exception {
        UUID id = UUID.randomUUID();
        when(users.findBankAccount(id, "ORGANIZER"))
                .thenThrow(new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.NOT_FOUND));
        mvc.perform(get("/internal/users/{id}/bank-account", id).header("X-Service-Token", "payment-test-token"))
                .andExpect(status().isNotFound());
    }

    @Test
    void userListAndVerificationRequireAdmin() throws Exception {
        UUID id = UUID.randomUUID();
        var attendee = jwt().authorities(new SimpleGrantedAuthority("ROLE_ATTENDEE"));
        var admin = jwt().authorities(new SimpleGrantedAuthority("ROLE_ADMIN"));
        when(users.findAll()).thenReturn(List.of(UserResponse.builder().id(id).status("LOCKED").build()));
        when(users.updateVerification(id, true)).thenReturn(UserResponse.builder().id(id).status("ACTIVE").build());
        mvc.perform(get("/api/v1/users").with(attendee)).andExpect(status().isForbidden());
        mvc.perform(patch("/api/v1/users/{id}/verification", id).param("verified", "true").with(attendee))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/v1/users").with(admin)).andExpect(status().isOk())
                .andExpect(jsonPath("$[0].status").value("LOCKED"));
        mvc.perform(patch("/api/v1/users/{id}/verification", id).param("verified", "true").with(admin))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("ACTIVE"));
    }

    @Test
    void internalUserResponseKeepsProfileContract() throws Exception {
        UUID id = UUID.randomUUID();
        when(users.find(id)).thenReturn(UserResponse.builder()
                .id(id).email("user@example.test").fullName("User Name").role("ATTENDEE")
                .isVerified(false).phone("0900000000").address("Ha Noi")
                .dob(java.time.LocalDate.of(2001, 5, 17))
                .build());

        mvc.perform(get("/internal/users/{id}", id))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(id.toString()))
                .andExpect(jsonPath("$.email").value("user@example.test"))
                .andExpect(jsonPath("$.fullName").value("User Name"))
                .andExpect(jsonPath("$.role").value("ATTENDEE"))
                .andExpect(jsonPath("$.isVerified").value(false))
                .andExpect(jsonPath("$.phone").value("0900000000"))
                .andExpect(jsonPath("$.address").value("Ha Noi"))
                // auth-service reads this straight into a LocalDate and the browser shows it in a
                // date input; both expect an ISO date string, not a timestamp array.
                .andExpect(jsonPath("$.dob").value("2001-05-17"));
    }

    @Test
    void notificationRecipientResponseKeepsRecipientContract() throws Exception {
        UUID id = UUID.randomUUID();
        when(users.notificationRecipients("all"))
                .thenReturn(List.of(new NotificationRecipientResponse(
                        id, "user@example.test", "User Name", "ATTENDEE")));

        mvc.perform(get("/internal/notification-recipients").param("target", "all"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].id").value(id.toString()))
                .andExpect(jsonPath("$[0].email").value("user@example.test"))
                .andExpect(jsonPath("$[0].fullName").value("User Name"))
                .andExpect(jsonPath("$[0].role").value("ATTENDEE"));
    }

    @Test
    void bankAccountGetReturnsSavedAccountForOrganizer() throws Exception {
        UUID organizerId = UUID.randomUUID();
        when(users.findBankAccount(organizerId, "ORGANIZER"))
                .thenReturn(new UserService.BankAccount("Vietcombank", "0071008899889", "PRESTIGE EVENTS JSC"));

        var identity = jwt()
                .jwt(t -> t.claim("userId", organizerId.toString()).claim("role", "ORGANIZER"))
                .authorities(new SimpleGrantedAuthority("ROLE_ORGANIZER"));

        mvc.perform(get("/api/v1/users/me/bank-account").with(identity))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.bankName").value("Vietcombank"))
                .andExpect(jsonPath("$.bankAccount").value("0071008899889"))
                .andExpect(jsonPath("$.bankOwner").value("PRESTIGE EVENTS JSC"));
    }

    @Test
    void bankAccountPutUpdatesAndReturnsAccountForOrganizer() throws Exception {
        UUID organizerId = UUID.randomUUID();
        var updated = new UserService.BankAccount("Techcombank", "19030012345678", "PRESTIGE EVENTS JSC");
        when(users.updateBankAccount(eq(organizerId), eq("ORGANIZER"), any())).thenReturn(updated);

        var identity = jwt()
                .jwt(t -> t.claim("userId", organizerId.toString()).claim("role", "ORGANIZER"))
                .authorities(new SimpleGrantedAuthority("ROLE_ORGANIZER"));

        mvc.perform(put("/api/v1/users/me/bank-account")
                        .with(identity)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"bankName\":\"Techcombank\",\"bankAccount\":\"19030012345678\",\"bankOwner\":\"PRESTIGE EVENTS JSC\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.bankName").value("Techcombank"))
                .andExpect(jsonPath("$.bankAccount").value("19030012345678"))
                .andExpect(jsonPath("$.bankOwner").value("PRESTIGE EVENTS JSC"));
    }

    @Test
    void bankAccountRejectsNonOrganizerRole() throws Exception {
        var identity = jwt()
                .jwt(t -> t.claim("userId", UUID.randomUUID().toString()).claim("role", "ATTENDEE"))
                .authorities(new SimpleGrantedAuthority("ROLE_ATTENDEE"));

        mvc.perform(get("/api/v1/users/me/bank-account").with(identity))
                .andExpect(status().isForbidden());
    }

    @Test
    void bankAccountAllowsVendorAndDeniesAdminAndAttendee() throws Exception {
        UUID id = UUID.randomUUID();
        var vendor = jwt().jwt(t -> t.claim("userId", id.toString()).claim("role", "VENDOR"))
                .authorities(new SimpleGrantedAuthority("ROLE_VENDOR"));
        when(users.findBankAccount(id, "VENDOR")).thenReturn(new UserService.BankAccount(null, null, null));
        when(users.updateBankAccount(eq(id), eq("VENDOR"), any())).thenReturn(new UserService.BankAccount("Bank", "123456", "Owner"));
        mvc.perform(get("/api/v1/users/me/bank-account").with(vendor)).andExpect(status().isOk());
        mvc.perform(put("/api/v1/users/me/bank-account").with(vendor).contentType(MediaType.APPLICATION_JSON)
                .content("{\"bankName\":\"Bank\",\"bankAccount\":\"123456\",\"bankOwner\":\"Owner\"}"))
                .andExpect(status().isOk());
        for (String role : List.of("ADMIN", "ATTENDEE")) {
            var identity = jwt().jwt(t -> t.claim("userId", id.toString()).claim("role", role))
                    .authorities(new SimpleGrantedAuthority("ROLE_" + role));
            mvc.perform(get("/api/v1/users/me/bank-account").with(identity)).andExpect(status().isForbidden());
            mvc.perform(put("/api/v1/users/me/bank-account").with(identity).contentType(MediaType.APPLICATION_JSON)
                    .content("{\"bankName\":\"Bank\",\"bankAccount\":\"123456\",\"bankOwner\":\"Owner\"}"))
                    .andExpect(status().isForbidden());
        }
    }

    @Test
    void bankAccountPutRejectsBlankPayload() throws Exception {
        UUID organizerId = UUID.randomUUID();
        var identity = jwt()
                .jwt(t -> t.claim("userId", organizerId.toString()).claim("role", "ORGANIZER"))
                .authorities(new SimpleGrantedAuthority("ROLE_ORGANIZER"));

        mvc.perform(put("/api/v1/users/me/bank-account")
                        .with(identity)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"bankName\":\"\",\"bankAccount\":\"\",\"bankOwner\":\"\"}"))
                .andExpect(status().isBadRequest());
    }
}
