package com.seatsync;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers
@SpringBootTest(properties="seatsync.expiry.enabled=false")
@AutoConfigureMockMvc
@ActiveProfiles("local")
class BookingApiTest {
    @Container static final PostgreSQLContainer<?> DB=new PostgreSQLContainer<>("postgres:16.6");
    @DynamicPropertySource static void database(DynamicPropertyRegistry r) { r.add("spring.datasource.url",DB::getJdbcUrl);r.add("spring.datasource.username",DB::getUsername);r.add("spring.datasource.password",DB::getPassword); }
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    record Client(MockHttpSession session,String token) {}
    Client login(String email) throws Exception {
        MvcResult bootstrap=mvc.perform(get("/api/auth/csrf")).andExpect(status().isOk()).andReturn();
        MockHttpSession session=(MockHttpSession)bootstrap.getRequest().getSession(false);
        String token=json.readTree(bootstrap.getResponse().getContentAsString()).get("token").asText();
        mvc.perform(post("/api/auth/login").session(session).header("X-CSRF-TOKEN",token).contentType(MediaType.APPLICATION_JSON)
            .content(json.writeValueAsString(java.util.Map.of("email",email,"password","seatsync-local-demo")))) .andExpect(status().isOk());
        MvcResult refreshed=mvc.perform(get("/api/auth/csrf").session(session)).andExpect(status().isOk()).andReturn();
        return new Client(session,json.readTree(refreshed.getResponse().getContentAsString()).get("token").asText());
    }
    @Test void catalogIncludesSeededEventMetadata() throws Exception {
        MvcResult response=mvc.perform(get("/api/events")).andExpect(status().isOk()).andReturn();
        JsonNode catalog=json.readTree(response.getResponse().getContentAsString());
        JsonNode featured=null;
        for (JsonNode node : catalog) if (node.get("id").asText().equals("10000000-0000-0000-0000-000000000001")) featured=node;
        assertThat(featured).isNotNull();
        assertThat(featured.get("title").asText()).isEqualTo("After Hours");
        assertThat(featured.get("category").asText()).isEqualTo("Music");
        assertThat(featured.get("artworkKey").asText()).isEqualTo("after-hours");
    }
    @Test void buyerLifecycleReplayAndPrivacy() throws Exception {
        Client buyer=login("buyer1@seatsync.local"), other=login("buyer2@seatsync.local");
        String event="10000000-0000-0000-0000-000000000001"; String key=UUID.randomUUID().toString();
        mvc.perform(post("/api/events/"+event+"/holds").session(buyer.session()).contentType(MediaType.APPLICATION_JSON).content("{\"seatIds\":[\"A7\"]}")).andExpect(status().isForbidden());
        MvcResult first=mvc.perform(post("/api/events/"+event+"/holds").session(buyer.session()).header("X-CSRF-TOKEN",buyer.token()).header("Idempotency-Key",key).contentType(MediaType.APPLICATION_JSON).content("{\"seatIds\":[\"A7\"]}"))
            .andExpect(status().isCreated()).andReturn();
        MvcResult replay=mvc.perform(post("/api/events/"+event+"/holds").session(buyer.session()).header("X-CSRF-TOKEN",buyer.token()).header("Idempotency-Key",key).contentType(MediaType.APPLICATION_JSON).content("{\"seatIds\":[\"A7\"]}"))
            .andExpect(status().isCreated()).andReturn();
        assertThat(json.readTree(replay.getResponse().getContentAsString())).isEqualTo(json.readTree(first.getResponse().getContentAsString()));
        mvc.perform(post("/api/events/"+event+"/holds").session(buyer.session()).header("X-CSRF-TOKEN",buyer.token()).header("Idempotency-Key",key).contentType(MediaType.APPLICATION_JSON).content("{\"seatIds\":[\"A8\"]}"))
            .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("KEY_REUSED"));
        mvc.perform(post("/api/events/"+event+"/holds").session(other.session()).header("X-CSRF-TOKEN",other.token()).contentType(MediaType.APPLICATION_JSON).content("{\"seatIds\":[\"A8\"]}"))
            .andExpect(status().isBadRequest());
        String id=json.readTree(first.getResponse().getContentAsString()).get("reservationId").asText();
        mvc.perform(post("/api/reservations/"+id+"/confirm").session(other.session()).header("X-CSRF-TOKEN",other.token()).header("Idempotency-Key",UUID.randomUUID().toString()))
            .andExpect(status().isForbidden());
        mvc.perform(get("/api/reservations/"+id).session(other.session())).andExpect(status().isNotFound());
        MvcResult map=mvc.perform(get("/api/events/"+event+"/seats")).andExpect(status().isOk()).andReturn();
        assertThat(map.getResponse().getContentAsString()).doesNotContain(id,"buyer1@seatsync.local");
        mvc.perform(post("/api/reservations/"+id+"/confirm").session(buyer.session()).header("X-CSRF-TOKEN",buyer.token()).header("Idempotency-Key",UUID.randomUUID().toString()))
            .andExpect(status().isOk()).andExpect(jsonPath("$.code").value("CONFIRMED"));
        mvc.perform(post("/api/reservations/"+id+"/cancel").session(buyer.session()).header("X-CSRF-TOKEN",buyer.token()).header("Idempotency-Key",UUID.randomUUID().toString()))
            .andExpect(status().isOk()).andExpect(jsonPath("$.code").value("CANCELLED"));
    }
    @Test void unrelatedOrganizerCannotInspectOrChangeEvent() throws Exception {
        Client organizer=login("organizer2@seatsync.local"); String event="10000000-0000-0000-0000-000000000001";
        MvcResult listing=mvc.perform(get("/api/organizer/events").session(organizer.session())).andExpect(status().isOk()).andReturn();
        assertThat(listing.getResponse().getContentAsString()).doesNotContain(event);
        mvc.perform(get("/api/organizer/events/"+event+"/reservations").session(organizer.session())).andExpect(status().isNotFound());
        mvc.perform(patch("/api/organizer/events/"+event+"/seats").session(organizer.session()).header("X-CSRF-TOKEN",organizer.token()).header("Idempotency-Key",UUID.randomUUID().toString()).contentType(MediaType.APPLICATION_JSON).content("{\"seatIds\":[\"A8\"],\"blocked\":true}"))
            .andExpect(status().isForbidden());
    }
    @Test void organizerCreatesPublishesAndManagesSeat() throws Exception {
        Client organizer=login("organizer1@seatsync.local"), buyer=login("buyer2@seatsync.local");
        String start=java.time.Instant.now().plusSeconds(86400).toString();
        String body=json.writeValueAsString(java.util.Map.of("title","Test event","venue","Hall","startsAt",start,"rows",2,"seatsPerRow",3,"category","Theatre","description","A short play."));
        MvcResult created=mvc.perform(post("/api/organizer/events").session(organizer.session()).header("X-CSRF-TOKEN",organizer.token()).contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isCreated()).andReturn();
        String event=json.readTree(created.getResponse().getContentAsString()).get("id").asText();
        mvc.perform(post("/api/organizer/events/"+event+"/publish").session(organizer.session()).header("X-CSRF-TOKEN",organizer.token())).andExpect(status().isOk());
        mvc.perform(patch("/api/organizer/events/"+event).session(organizer.session()).header("X-CSRF-TOKEN",organizer.token()).contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isConflict());
        mvc.perform(patch("/api/organizer/events/"+event+"/seats").session(organizer.session()).header("X-CSRF-TOKEN",organizer.token()).header("Idempotency-Key",UUID.randomUUID().toString()).contentType(MediaType.APPLICATION_JSON).content("{\"seatIds\":[\"A1\"],\"blocked\":true}"))
            .andExpect(status().isOk());
        mvc.perform(post("/api/events/"+event+"/holds").session(buyer.session()).header("X-CSRF-TOKEN",buyer.token()).header("Idempotency-Key",UUID.randomUUID().toString()).contentType(MediaType.APPLICATION_JSON).content("{\"seatIds\":[\"A1\"]}"))
            .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("SEAT_UNAVAILABLE"));
        mvc.perform(get("/api/events/"+event+"/seats")).andExpect(status().isOk()).andExpect(jsonPath("$.counts.BLOCKED").value(1)).andExpect(jsonPath("$.counts.FREE").value(5)).andExpect(jsonPath("$.category").value("Theatre")).andExpect(jsonPath("$.description").value("A short play."));
        MvcResult listing=mvc.perform(get("/api/organizer/events").session(organizer.session())).andExpect(status().isOk()).andReturn();
        JsonNode listed=null;
        for (JsonNode node : json.readTree(listing.getResponse().getContentAsString())) if (node.get("id").asText().equals(event)) listed=node;
        assertThat(listed).isNotNull();
        assertThat(listed.get("freeCount").asInt()).isEqualTo(5);
        assertThat(listed.get("seatCount").asInt()).isEqualTo(6);
        assertThat(listed.get("confirmedCount").asInt()).isZero();
    }
}

